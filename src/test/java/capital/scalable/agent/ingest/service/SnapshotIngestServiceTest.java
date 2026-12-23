package capital.scalable.agent.ingest.service;

import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.broker.model.ObservedTrade;
import static org.mockito.Mockito.when;
import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.ingest.IngestFixtures;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.portfolio.model.StoredSnapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A cosmetic call failing must not cost the user their holdings; a holdings or watchlist failure
 * must, because a snapshot missing those is a wrong answer and not a degraded one.
 *
 * <p>A missing fixture stands in for a failing endpoint: the offline client raises for a command
 * it has no recording of, as the real one raises for a command that failed.
 */
@DisplayName("the snapshot ingest stores one whole read, tolerating only the two cosmetic figures")
class SnapshotIngestServiceTest {

	private static final String DATABASE = "agent_snapshot_ingest_test";

	private static final Path FIXTURES = Path.of("tests", "fixtures").toAbsolutePath().normalize();

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"),
			List.of("whoami", "broker holdings", "broker watchlist", "broker overview", "broker cash-breakdown"));

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-19T10:00:00Z"), ZoneOffset.UTC);

	/** The shipped fixtures with one recording removed, so that command fails. */
	private static Path without(Path dir, String filename) throws IOException {
		try (Stream<Path> files = Files.list(FIXTURES)) {
			for (Path file : files.toList()) {
				Files.copy(file, dir.resolve(file.getFileName()));
			}
		}
		Files.deleteIfExists(dir.resolve(filename));
		return dir;
	}

	private static IngestFixtures over(Path fixtures) {
		return over(fixtures, CLOCK);
	}

	private static IngestFixtures over(Path fixtures, Clock clock) {
		return new IngestFixtures(DATABASE, ScClient.offline(GUARD, fixtures), clock);
	}

	@Test
	@DisplayName("a full read is stored with its totals and the time it was read, and recorded as a success")
	void storesTheRead() {
		try (IngestFixtures fixtures = over(FIXTURES)) {
			fixtures.reset();
			StoredSnapshot read = fixtures.snapshot.ingest();

			StoredSnapshot stored = fixtures.store.latest().orElseThrow();
			assertThat(stored).isEqualTo(read);
			assertThat(stored.holdings()).isNotEmpty();
			assertThat(stored.watchlist()).isNotEmpty();
			assertThat(stored.total()).isEqualByComparingTo("48269.82");
			assertThat(stored.cash()).isEqualByComparingTo("3180.22");
			assertThat(stored.observedAt()).isEqualTo(CLOCK.instant());
			assertThat(fixtures.state.state(IngestDataset.SNAPSHOT).orElseThrow().lastSuccess())
					.isEqualTo(CLOCK.instant());
		}
	}

	@Test
	@DisplayName("a failed overview stores the total absent, not zero, and keeps the holdings")
	void overviewFailureDegrades(@TempDir Path dir) throws IOException {
		try (IngestFixtures fixtures = over(without(dir, "broker-overview.json"))) {
			fixtures.reset();
			fixtures.snapshot.ingest();

			StoredSnapshot stored = fixtures.store.latest().orElseThrow();
			assertThat(stored.holdings()).isNotEmpty();
			assertThat(stored.total()).isNull();
			assertThat(stored.cash()).isEqualByComparingTo("3180.22");
		}
	}

	@Test
	@DisplayName("a failed cash breakdown stores the cash absent and keeps the holdings")
	void cashFailureDegrades(@TempDir Path dir) throws IOException {
		try (IngestFixtures fixtures = over(without(dir, "broker-cash-breakdown.json"))) {
			fixtures.reset();
			fixtures.snapshot.ingest();

			StoredSnapshot stored = fixtures.store.latest().orElseThrow();
			assertThat(stored.holdings()).isNotEmpty();
			assertThat(stored.cash()).isNull();
			assertThat(stored.total()).isEqualByComparingTo("48269.82");
		}
	}

	@Test
	@DisplayName("a failed holdings read is not tolerated: it is recorded and the last good read stands")
	void holdingsFailureKeepsTheLastRead(@TempDir Path dir) throws IOException {
		assertThat(failureKeepsTheLastRead(dir, "broker-holdings.json")).isTrue();
	}

	@Test
	@DisplayName("a failed watchlist read is not tolerated either, and costs the last read nothing")
	void watchlistFailureKeepsTheLastRead(@TempDir Path dir) throws IOException {
		assertThat(failureKeepsTheLastRead(dir, "broker-watchlist.json")).isTrue();
	}

	/** Whether the failure was recorded as current and the last good read still stands. */
	private static boolean failureKeepsTheLastRead(Path dir, String missing) throws IOException {
		try (IngestFixtures good = over(FIXTURES);
				IngestFixtures broken = over(without(dir, missing),
						Clock.offset(CLOCK, Duration.ofMinutes(1)))) {
			good.reset();
			StoredSnapshot last = good.snapshot.ingest();

			assertThatThrownBy(broken.snapshot::ingest).isInstanceOf(BrokerException.class);

			var state = broken.state.state(IngestDataset.SNAPSHOT).orElseThrow();
			return broken.store.latest().filter(last::equals).isPresent() && state.failing()
					&& !state.lastError().isBlank();
		}
	}

	@Test
	@DisplayName("an answer without holdings is refused, unless the account is worth no more than its cash")
	void lostHoldingsAreRefused(@TempDir Path dir) throws IOException {
		without(dir, "broker-holdings.json");
		Files.writeString(dir.resolve("broker-holdings.json"), "{\"ok\":true,\"data\":{\"result\":{\"items\":[]}}}");
		try (IngestFixtures good = over(FIXTURES); IngestFixtures empty = over(dir, Clock.offset(CLOCK, Duration.ofMinutes(1)))) {
			good.reset();
			StoredSnapshot last = good.snapshot.ingest();

			assertThatThrownBy(empty.snapshot::ingest).isInstanceOf(IllegalStateException.class);
			assertThat(empty.store.latest()).contains(last);
			assertThat(empty.state.state(IngestDataset.SNAPSHOT).orElseThrow().failing()).isTrue();

			LocalDateTime now = LocalDateTime.ofInstant(CLOCK.instant(), ZoneOffset.UTC);
			when(empty.trades.all()).thenReturn(sales(last, now, new BigDecimal("0.5")));
			assertThatThrownBy(empty.snapshot::ingest).as("half was sold").isInstanceOf(IllegalStateException.class);
			when(empty.trades.all()).thenReturn(sales(last, now, BigDecimal.ONE));
			assertThat(empty.snapshot.ingest().holdings()).as("each was sold").isEmpty();

			good.snapshot.ingest();
			when(empty.trades.all()).thenReturn(List.of());
			Path overview = dir.resolve("broker-overview.json");
			Files.writeString(overview, Files.readString(overview).replace("48269.82", "3180.22"));
			empty.snapshot.ingest();
			assertThat(empty.store.latest().orElseThrow().holdings()).isEmpty();
		}
	}

	/** Every holding bought, then this share of it sold. */
	private static List<ObservedTrade> sales(StoredSnapshot of, LocalDateTime at, BigDecimal share) {
		return of.holdings().stream().flatMap(held -> Stream.of(
				trade(held, at, Trade.Kind.BUY, held.quantity()),
				trade(held, at, Trade.Kind.SELL, held.quantity().multiply(share)))).toList();
	}

	private static ObservedTrade trade(Holding of, LocalDateTime at, Trade.Kind kind, BigDecimal quantity) {
		return new ObservedTrade(new Trade(at.toLocalDate(), of.isin(), of.name(), kind, quantity, BigDecimal.TEN), at,
				of.isin() + kind, "settled", false);
	}
}
