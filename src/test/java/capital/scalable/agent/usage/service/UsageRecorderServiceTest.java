package capital.scalable.agent.usage.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.usage.model.UsageEvent;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.model.UsageSpend;
import capital.scalable.agent.usage.model.UsageTotals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.data.Offset.offset;

/**
 * Telemetry that can fail a real call is worse than no telemetry — it turns a full disk into a
 * missed alert.
 */
class UsageRecorderServiceTest {

	private static final Clock FIXED =
			Clock.fixed(Instant.parse("2026-08-09T10:00:00Z"), ZoneOffset.UTC);

	private static final LocalDate TODAY = LocalDate.of(2026, 8, 9);

	@Test
	@DisplayName("calls are counted per kind")
	void countsPerKind() {
		UsageRecorderService recorder = UsageRecorderService.inMemory(FIXED);
		recorder.record(UsageKind.CLI, "broker holdings", "status");
		recorder.record(UsageKind.CLI, "whoami", "status");
		recorder.record(UsageKind.HTTP, "telegram", "monitor");

		assertThat(recorder.countFor(TODAY, UsageKind.CLI)).isEqualTo(2);
		assertThat(recorder.countFor(TODAY, UsageKind.HTTP)).isEqualTo(1);
		assertThat(recorder.countFor(TODAY, UsageKind.API)).isZero();
		assertThat(recorder.totalFor(TODAY)).isEqualTo(3);
	}

	@Test
	@DisplayName("a failing sink never surfaces as a failed call")
	void sinkFailureIsSwallowed() {
		// The whole point: a full disk must not become a missed alert.
		UsageRecorderService recorder = new UsageRecorderService(FIXED, event -> {
			throw new IllegalStateException("disk full");
		});

		assertThatCode(() -> recorder.record(UsageKind.CLI, "broker holdings", "status"))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("events carry the feature so a tally can be attributed")
	void eventsCarryFeature() {
		List<UsageEvent> written = new ArrayList<>();
		new UsageRecorderService(FIXED, written::add)
				.record(UsageKind.API, "answer", "chat");

		assertThat(written).singleElement().satisfies(event -> {
			assertThat(event.feature()).isEqualTo("chat");
			assertThat(event.command()).isEqualTo("answer");
			assertThat(event.day()).isEqualTo(TODAY);
		});
	}

	@Test
	@DisplayName("a missing feature is empty, not null, so a tally never breaks on it")
	void missingFeatureIsEmpty() {
		List<UsageEvent> written = new ArrayList<>();
		new UsageRecorderService(FIXED, written::add).record(UsageKind.CLI, "whoami", null);

		assertThat(written).singleElement()
				.satisfies(event -> assertThat(event.feature()).isEmpty());
	}

	@Test
	@DisplayName("tokens and cost accumulate across calls")
	void spendAccumulates() {
		UsageRecorderService recorder = UsageRecorderService.inMemory(FIXED);
		recorder.record(UsageKind.API, "claude-opus-5", "chat",
				Map.of(UsageRecorderService.TOKENS_IN, 9_600, UsageRecorderService.TOKENS_OUT, 2_540,
						UsageRecorderService.COST_USD, 0.0125));
		recorder.record(UsageKind.API, "claude-opus-5", "chat",
				Map.of(UsageRecorderService.TOKENS_IN, 400, UsageRecorderService.TOKENS_OUT, 60,
						UsageRecorderService.COST_USD, 0.002));

		UsageSpend spend = recorder.spendFor(TODAY);

		assertThat(spend.tokensIn()).isEqualTo(10_000);
		assertThat(spend.tokensOut()).isEqualTo(2_600);
		assertThat(spend.costUsd()).isEqualTo(0.0145, offset(1e-9));
		assertThat(recorder.countFor(TODAY, UsageKind.API)).isEqualTo(2);
	}

	@Test
	@DisplayName("a backend that cannot say what a call cost still has the call counted")
	void unpricedCallStillCounts() {
		UsageRecorderService recorder = UsageRecorderService.inMemory(FIXED);
		recorder.record(UsageKind.API, "claude-opus-5", "chat");

		assertThat(recorder.countFor(TODAY, UsageKind.API)).isEqualTo(1);
		// Not empty: the tally says the spend is unknown, which a plain zero would call free.
		assertThat(recorder.spendFor(TODAY).unpricedModelCalls()).isEqualTo(1);
		assertThat(recorder.spendFor(TODAY).costUsd()).isZero();
		assertThat(recorder.totals().spend().unpricedModelCalls()).isEqualTo(1);
	}

	@Test
	@DisplayName("a priced call and a broker call add nothing to the unpriced count")
	void pricedCallsAreNotUnpriced() {
		UsageRecorderService recorder = UsageRecorderService.inMemory(FIXED);
		recorder.record(UsageKind.API, "m", "chat", Map.of(UsageRecorderService.COST_USD, 0d));
		recorder.record(UsageKind.CLI, "whoami", "status");

		assertThat(recorder.spendFor(TODAY).unpricedModelCalls()).isZero();
	}

	@Test
	@DisplayName("thinking tokens are summed like any other figure, not dropped")
	void thinkingTokensAreTallied() {
		// They were recorded on the exchange and lost by the journal, which had no column for
		// them: the day's tally under-reported what a reasoning model actually spent.
		UsageRecorderService recorder = UsageRecorderService.inMemory(FIXED);
		recorder.record(UsageKind.API, "m", "chat",
				Map.of(UsageRecorderService.THINKING_TOKENS, 1_841));

		assertThat(recorder.spendFor(TODAY).thinkingTokens()).isEqualTo(1_841);
		assertThat(recorder.totals().spend().thinkingTokens()).isEqualTo(1_841);
	}

	@Test
	@DisplayName("a durable tally wins over the in-memory one, as the counts do")
	void durableSpendWins() {
		UsageRecorderService recorder = UsageRecorderService.inMemory(FIXED);
		recorder.record(UsageKind.API, "m", "chat",
				Map.of(UsageRecorderService.TOKENS_IN, 5));
		recorder.readSpendFrom(day -> new UsageSpend(9_000, 1_000, 0, 0, 0, 0.5, 0));

		// Otherwise a restart reports this process's tokens beside every process's call count,
		// which understates spend while the count looks right.
		assertThat(recorder.spendFor(TODAY).tokensIn()).isEqualTo(9_000);
	}

	@Test
	@DisplayName("without a durable log the all-time tally is this process's own, and says so by its span")
	void inMemoryTotalsSpanWhatWasRecorded() {
		UsageRecorderService recorder = UsageRecorderService.inMemory(FIXED);
		recorder.record(UsageKind.CLI, "broker holdings", "status");
		recorder.record(UsageKind.HTTP, "telegram", "monitor");
		recorder.record(UsageKind.API, "m", "chat",
				Map.of(UsageRecorderService.TOKENS_IN, 30, UsageRecorderService.COST_USD, 0.5));

		UsageTotals totals = recorder.totals();

		assertThat(totals.cliCalls()).isEqualTo(1);
		assertThat(totals.httpCalls()).isEqualTo(1);
		assertThat(totals.total()).isEqualTo(3);
		assertThat(totals.spend().tokensIn()).isEqualTo(30);
		assertThat(totals.spend().costUsd()).isEqualTo(0.5, offset(1e-9));
		assertThat(totals.firstDay()).isEqualTo(TODAY);
		assertThat(totals.lastDay()).isEqualTo(TODAY);
	}

	@Test
	@DisplayName("a durable all-time tally wins over the in-memory one")
	void durableTotalsWin() {
		UsageRecorderService recorder = UsageRecorderService.inMemory(FIXED);
		recorder.record(UsageKind.CLI, "whoami", "status");
		recorder.readTotalsFrom(() -> new UsageTotals(LocalDate.of(2026, 5, 1), TODAY,
				900, 10, 40, new UsageSpend(1, 2, 3, 4, 0, 5d, 0)));

		assertThat(recorder.totals().cliCalls()).isEqualTo(900);
		assertThat(recorder.totals().firstDay()).isEqualTo(LocalDate.of(2026, 5, 1));
	}

	@Test
	@DisplayName("nothing recorded at all reports no span")
	void emptyTotalsHaveNoSpan() {
		assertThat(UsageRecorderService.inMemory(FIXED).totals().isEmpty()).isTrue();
		assertThat(UsageRecorderService.inMemory(FIXED).totals().firstDay()).isNull();
	}

	@Test
	@DisplayName("figures travel on the event, so a sink can persist them")
	void eventsCarryFigures() {
		List<UsageEvent> written = new ArrayList<>();
		new UsageRecorderService(FIXED, written::add).record(UsageKind.API, "m", "chat",
				Map.of(UsageRecorderService.TOKENS_IN, 12));

		assertThat(written).singleElement().satisfies(event ->
				assertThat(event.figures()).containsEntry(UsageRecorderService.TOKENS_IN, 12));
	}

	@Test
	@DisplayName("concurrent recording loses no counts")
	void concurrentRecordingIsExact() throws Exception {
		// The monitor, the chat poller and a tool call can all be in flight at once.
		UsageRecorderService recorder = UsageRecorderService.inMemory(FIXED);
		int threads = 8;
		int perThread = 250;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);

		for (int i = 0; i < threads; i++) {
			pool.submit(() -> {
				start.await();
				for (int call = 0; call < perThread; call++) {
					recorder.record(UsageKind.CLI, "broker holdings", "monitor");
				}
				return null;
			});
		}
		start.countDown();
		pool.shutdown();
		assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();

		assertThat(recorder.countFor(TODAY, UsageKind.CLI))
				.isEqualTo((long) threads * perThread);
	}
}
