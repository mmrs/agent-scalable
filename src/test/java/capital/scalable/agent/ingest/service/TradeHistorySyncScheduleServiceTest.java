package capital.scalable.agent.ingest.service;

import static org.mockito.Mockito.never;
import capital.scalable.agent.ingest.model.IngestDataset;
import static org.mockito.Mockito.times;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;
import capital.scalable.agent.schedule.service.SnapshotCaptureService;
import capital.scalable.agent.portfolio.model.StoredSnapshot;
import capital.scalable.agent.broker.exception.BrokerException;
import static org.mockito.Mockito.verify;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.ObservedTrade;
import capital.scalable.agent.broker.repository.MongoTradeHistoryRepository;
import capital.scalable.agent.broker.repository.ReconciliationStampDocumentRepository;
import capital.scalable.agent.broker.repository.TradeHistoryDocumentRepository;
import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.broker.service.TradeEnrichmentService;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.repository.CashFlowHistoryRepository;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.ingest.service.IncomeEnrichmentService;
import capital.scalable.agent.ingest.service.PriceTopUpService;
import capital.scalable.agent.engine.model.Trade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The only thing left that writes to the trade history cache — a report only ever reads it now.
 */
class TradeHistorySyncScheduleServiceTest {

	private static final String DATABASE = "agent_trade_sync_test";

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"), List.of("broker transactions"));

	private static MongoTestSupport.Handle mongo;

	private static MongoTradeHistoryRepository history;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		history = new MongoTradeHistoryRepository(
				mongo.repository(TradeHistoryDocumentRepository.class),
				mongo.repository(ReconciliationStampDocumentRepository.class),
				mongo.template());
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.emptyDatabase();
	}

	private static Path script(Path dir, String stdout) throws IOException {
		Path file = dir.resolve("sc");
		Files.writeString(file, "#!/bin/sh\ncat <<'JSON'\n" + stdout + "\nJSON\nexit 0\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		return file;
	}

	private static String trade(String id, String when) {
		return "{\"id\": \"" + id + "\", \"status\": \"settled\", \"side\": \"sell\", "
				+ "\"last_event_datetime\": \"" + when + "\", \"quantity\": 1, "
				+ "\"amount\": 100, \"isin\": \"US1\"}";
	}

	/** Recent, not just present: a seed older than history-cache would age out and go cold. */
	private static void seedWarm(TradeHistoryRepository target) {
		target.cache(List.of(new ObservedTrade(
				new Trade(LocalDate.parse("2026-08-01"), "US2", "US2", Trade.Kind.BUY,
						BigDecimal.ONE, BigDecimal.TEN),
				LocalDateTime.parse("2026-08-01T10:00:00"), "seed", "settled", false)),
				Instant.parse("2026-08-01T00:00:00Z"));
		// Stamped as production always is after a cold rebuild, so the tick under test takes
		// the warm path rather than owing a reconciliation.
		target.stampReconciled(Instant.parse("2026-08-17T11:00:00Z"));
	}

	private static TradeNormaliserService normaliser(TradeHistoryRepository target) {
		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(target, Duration.ofDays(60), Duration.ofDays(2), Duration.ofDays(1),
				Clock.fixed(Instant.parse("2026-08-17T12:00:00Z"), ZoneOffset.UTC));
		return normaliser;
	}

	@Test
	@DisplayName("a tick fetches and persists, the same as any other warm fetch")
	void tickPersistsWhatItFetches(@TempDir Path dir) throws IOException {
		String cli = script(dir, "{\"ok\": true, \"command\": \"broker.transactions\", "
				+ "\"data\": {\"items\": [" + trade("synced", "2026-08-16T09:00:00Z") + "]}}")
				.toString();
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));
		seedWarm(history);

		new TradeHistorySyncScheduleService(normaliser(history), noEnrichment(),
				noIncomeEnrichment(), client, mock(PriceTopUpService.class), mock(IngestStateService.class), mock(SessionIngestService.class), breaker(), mock(CashFlowHistoryRepository.class), mock(SnapshotIngestService.class), mock(SnapshotCaptureService.class)).sync();

		assertThat(history.cachedBefore(LocalDateTime.parse("2026-09-01T00:00:00")))
				.extracting(ObservedTrade::txId)
				.contains("synced");
	}

	@Test
	@DisplayName("offline, a tick does nothing rather than page a fixture on a timer")
	void offlineTickIsANoOp(@TempDir Path dir) {
		ScClient offline = ScClient.offline(GUARD, dir);

		new TradeHistorySyncScheduleService(normaliser(history), noEnrichment(),
				noIncomeEnrichment(), offline, mock(PriceTopUpService.class), mock(IngestStateService.class), mock(SessionIngestService.class), breaker(), mock(CashFlowHistoryRepository.class), mock(SnapshotIngestService.class), mock(SnapshotCaptureService.class)).sync();

		assertThat(history.isEmpty()).isTrue();
	}

	@Test
	@DisplayName("a broker failure does not escape the tick")
	void brokerFailureStaysContained(@TempDir Path dir) throws IOException {
		Path file = dir.resolve("sc");
		Files.writeString(file, "#!/bin/sh\nexit 1\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		ScClient client = ScClient.live(file.toString(), GUARD, Duration.ofSeconds(5));
		seedWarm(history);

		assertThatCode(() -> new TradeHistorySyncScheduleService(normaliser(history),
				noEnrichment(), noIncomeEnrichment(), client, mock(PriceTopUpService.class), mock(IngestStateService.class), mock(SessionIngestService.class), breaker(), mock(CashFlowHistoryRepository.class), mock(SnapshotIngestService.class), mock(SnapshotCaptureService.class)).sync())
				.as("a scheduled task that throws is never rescheduled, which would end syncing "
						+ "entirely with nothing but a log line to show it happened")
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("a database failure does not escape the tick either")
	void databaseFailureStaysContained(@TempDir Path dir) throws IOException {
		// The broker call itself succeeds; it is the write afterwards that fails — the case a
		// catch on BrokerException alone would miss entirely.
		String cli = script(dir, "{\"ok\": true, \"command\": \"broker.transactions\", "
				+ "\"data\": {\"items\": [" + trade("synced", "2026-08-16T09:00:00Z") + "]}}")
				.toString();
		ScClient client = ScClient.live(cli, GUARD, Duration.ofSeconds(5));

		// A mock, not the container: a database that is up cannot be told to fail on cue.
		TradeHistoryRepository failing = mock(TradeHistoryRepository.class);
		// Stamped recently, or the tick owes a reconciliation and never reaches cache() — the
		// mock's default empty stamp once made this test pass without exercising anything.
		when(failing.lastReconciled()).thenReturn(Optional.of(Instant.parse("2026-08-17T11:00:00Z")));
		doThrow(new IllegalStateException("no connection")).when(failing).cache(anyList(), any());

		assertThatCode(() -> new TradeHistorySyncScheduleService(normaliser(failing),
				noEnrichment(), noIncomeEnrichment(), client, mock(PriceTopUpService.class), mock(IngestStateService.class), mock(SessionIngestService.class), breaker(), mock(CashFlowHistoryRepository.class), mock(SnapshotIngestService.class), mock(SnapshotCaptureService.class)).sync())
				.as("a database wobble is not a BrokerException, and must not escape either")
				.doesNotThrowAnyException();
	}
	/** Enrichment with nothing to do: an empty work list, so the tick's sync stays the subject. */
	private static TradeEnrichmentService noEnrichment() {
		return new TradeEnrichmentService(mock(TradeHistoryRepository.class),
				Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), 5);
	}

	/** A mocked repository answers no work list, so the tick spends nothing on income either. */
	private static IncomeEnrichmentService noIncomeEnrichment() {
		return new IncomeEnrichmentService(mock(IncomeHistoryRepository.class),
				Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
	}

	@Test
	@DisplayName("a session that ended is recorded from this read too, and a direct read hears of it")
	void endedSessionIsRecorded() {
		TradeNormaliserService trades = mock(TradeNormaliserService.class);
		when(trades.caching()).thenReturn(true);
		when(trades.fetch(any())).thenThrow(new BrokerException.SessionExpired());
		SessionIngestService session = mock(SessionIngestService.class);
		TradeHistorySyncScheduleService sync = new TradeHistorySyncScheduleService(trades, noEnrichment(),
				noIncomeEnrichment(), mock(ScClient.class), mock(PriceTopUpService.class),
				mock(IngestStateService.class), session, breaker(), mock(CashFlowHistoryRepository.class), mock(SnapshotIngestService.class), mock(SnapshotCaptureService.class));

		assertThatThrownBy(sync::read).isInstanceOf(BrokerException.SessionExpired.class);

		verify(session).refused(any(BrokerException.SessionExpired.class));
	}

	@Test
	@DisplayName("a rate limit here pauses every broker read, and a pause from elsewhere is kept to")
	void rateLimitIsShared() {
		TradeNormaliserService trades = mock(TradeNormaliserService.class);
		when(trades.caching()).thenReturn(true);
		when(trades.fetch(any())).thenThrow(new BrokerException.RateLimited("slow down"));
		RateLimitBreakerService breaker = breaker();
		TradeHistorySyncScheduleService sync = new TradeHistorySyncScheduleService(trades, noEnrichment(),
				noIncomeEnrichment(), mock(ScClient.class), mock(PriceTopUpService.class),
				mock(IngestStateService.class), mock(SessionIngestService.class), breaker, mock(CashFlowHistoryRepository.class), mock(SnapshotIngestService.class), mock(SnapshotCaptureService.class));

		sync.sync();
		assertThat(breaker.isOpen()).isTrue();
		sync.sync();

		verify(trades, times(1)).fetch(any());
	}

	@Test
	@DisplayName("a detail read refused after the trades are stored leaves the read a success, and still pauses")
	void refusedDetailsKeepTheRead() {
		TradeNormaliserService trades = mock(TradeNormaliserService.class);
		when(trades.caching()).thenReturn(true);
		when(trades.fetch(any())).thenReturn(List.of());
		TradeEnrichmentService enrichment = mock(TradeEnrichmentService.class);
		when(enrichment.enrichSpending(any())).thenThrow(new BrokerException.RateLimited("slow down"));
		IngestStateService state = mock(IngestStateService.class);
		RateLimitBreakerService breaker = breaker();

		assertThat(new TradeHistorySyncScheduleService(trades, enrichment, noIncomeEnrichment(),
				mock(ScClient.class), mock(PriceTopUpService.class), state, mock(SessionIngestService.class),
				breaker,
				mock(CashFlowHistoryRepository.class), mock(SnapshotIngestService.class), mock(SnapshotCaptureService.class)).read()).isTrue();

		verify(state).succeeded(IngestDataset.TRANSACTIONS);
		verify(state, never()).failed(any(), any());
		assertThat(breaker.isOpen()).isTrue();
	}

	@Test
	@DisplayName("a changed cash movement has the total read again, retried until that works, then left alone")
	void changedMovementRefreshesTheTotal() {
		TradeNormaliserService trades = mock(TradeNormaliserService.class);
		when(trades.caching()).thenReturn(true);
		when(trades.fetch(any())).thenReturn(List.of());
		CashFlowHistoryRepository cash = mock(CashFlowHistoryRepository.class);
		List<ObservedCashFlow> one = List.of(mock(ObservedCashFlow.class));
		SnapshotIngestService snapshot = mock(SnapshotIngestService.class);
		SnapshotCaptureService captures = mock(SnapshotCaptureService.class);
		TradeHistorySyncScheduleService sync = new TradeHistorySyncScheduleService(trades, noEnrichment(),
				noIncomeEnrichment(), mock(ScClient.class), mock(PriceTopUpService.class),
				mock(IngestStateService.class), mock(SessionIngestService.class), breaker(), cash, snapshot, captures);

		// Arrived, and the first total read fails; unchanged twice; then withdrawn by the broker.
		when(cash.all()).thenReturn(List.of(), one, one, one, one, one, one, List.of());
		when(snapshot.ingest()).thenThrow(new IllegalStateException("no answer"))
				.thenReturn(mock(StoredSnapshot.class));

		assertThat(sync.read()).as("the sync itself succeeded").isTrue();
		verify(captures, never()).captureStored();
		sync.read();
		verify(captures, times(1)).captureStored();
		sync.read();
		verify(snapshot, times(2)).ingest();
		sync.read();
		verify(snapshot, times(3)).ingest();
	}

	private static RateLimitBreakerService breaker() {
		return new RateLimitBreakerService(Duration.ofMinutes(15), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
	}
}
