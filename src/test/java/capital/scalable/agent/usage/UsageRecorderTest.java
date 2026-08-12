package capital.scalable.agent.usage;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Telemetry that can fail a real call is worse than no telemetry — it turns a full disk into a
 * missed alert.
 */
class UsageRecorderTest {

	private static final Clock FIXED =
			Clock.fixed(Instant.parse("2026-08-09T10:00:00Z"), ZoneOffset.UTC);

	private static final LocalDate TODAY = LocalDate.of(2026, 8, 9);

	@Test
	@DisplayName("calls are counted per kind")
	void countsPerKind() {
		UsageRecorder recorder = UsageRecorder.inMemory(FIXED);
		recorder.record(UsageRecorder.Kind.CLI, "broker holdings", "status");
		recorder.record(UsageRecorder.Kind.CLI, "whoami", "status");
		recorder.record(UsageRecorder.Kind.HTTP, "telegram", "monitor");

		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.CLI)).isEqualTo(2);
		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.HTTP)).isEqualTo(1);
		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.API)).isZero();
		assertThat(recorder.totalFor(TODAY)).isEqualTo(3);
	}

	@Test
	@DisplayName("a failing sink never surfaces as a failed call")
	void sinkFailureIsSwallowed() {
		// The whole point: a full disk must not become a missed alert.
		UsageRecorder recorder = new UsageRecorder(FIXED, event -> {
			throw new IllegalStateException("disk full");
		});

		assertThatCode(() -> recorder.record(UsageRecorder.Kind.CLI, "broker holdings", "status"))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("events carry the feature so a tally can be attributed")
	void eventsCarryFeature() {
		List<UsageRecorder.Event> written = new ArrayList<>();
		new UsageRecorder(FIXED, written::add)
				.record(UsageRecorder.Kind.API, "answer", "chat");

		assertThat(written).singleElement().satisfies(event -> {
			assertThat(event.feature()).isEqualTo("chat");
			assertThat(event.command()).isEqualTo("answer");
			assertThat(event.day()).isEqualTo(TODAY);
		});
	}

	@Test
	@DisplayName("a missing feature is empty, not null, so a tally never breaks on it")
	void missingFeatureIsEmpty() {
		List<UsageRecorder.Event> written = new ArrayList<>();
		new UsageRecorder(FIXED, written::add).record(UsageRecorder.Kind.CLI, "whoami", null);

		assertThat(written).singleElement()
				.satisfies(event -> assertThat(event.feature()).isEmpty());
	}

	@Test
	@DisplayName("tokens and cost accumulate across calls")
	void spendAccumulates() {
		UsageRecorder recorder = UsageRecorder.inMemory(FIXED);
		recorder.record(UsageRecorder.Kind.API, "claude-opus-5", "chat",
				Map.of(UsageRecorder.TOKENS_IN, 9_600, UsageRecorder.TOKENS_OUT, 2_540,
						UsageRecorder.COST_USD, 0.0125));
		recorder.record(UsageRecorder.Kind.API, "claude-opus-5", "chat",
				Map.of(UsageRecorder.TOKENS_IN, 400, UsageRecorder.TOKENS_OUT, 60,
						UsageRecorder.COST_USD, 0.002));

		UsageRecorder.Spend spend = recorder.spendFor(TODAY);

		assertThat(spend.tokensIn()).isEqualTo(10_000);
		assertThat(spend.tokensOut()).isEqualTo(2_600);
		assertThat(spend.costUsd()).isEqualTo(0.0145, org.assertj.core.data.Offset.offset(1e-9));
		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.API)).isEqualTo(2);
	}

	@Test
	@DisplayName("a backend that cannot say what a call cost still has the call counted")
	void unpricedCallStillCounts() {
		UsageRecorder recorder = UsageRecorder.inMemory(FIXED);
		recorder.record(UsageRecorder.Kind.API, "claude-opus-5", "chat");

		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.API)).isEqualTo(1);
		assertThat(recorder.spendFor(TODAY).isEmpty()).isTrue();
	}

	@Test
	@DisplayName("a durable tally wins over the in-memory one, as the counts do")
	void durableSpendWins() {
		UsageRecorder recorder = UsageRecorder.inMemory(FIXED);
		recorder.record(UsageRecorder.Kind.API, "m", "chat",
				Map.of(UsageRecorder.TOKENS_IN, 5));
		recorder.readSpendFrom(day -> new UsageRecorder.Spend(9_000, 1_000, 0, 0, 0.5));

		// Otherwise a restart reports this process's tokens beside every process's call count,
		// which understates spend while the count looks right.
		assertThat(recorder.spendFor(TODAY).tokensIn()).isEqualTo(9_000);
	}

	@Test
	@DisplayName("without a durable log the all-time tally is this process's own, and says so by its span")
	void inMemoryTotalsSpanWhatWasRecorded() {
		UsageRecorder recorder = UsageRecorder.inMemory(FIXED);
		recorder.record(UsageRecorder.Kind.CLI, "broker holdings", "status");
		recorder.record(UsageRecorder.Kind.HTTP, "telegram", "monitor");
		recorder.record(UsageRecorder.Kind.API, "m", "chat",
				Map.of(UsageRecorder.TOKENS_IN, 30, UsageRecorder.COST_USD, 0.5));

		UsageRecorder.Totals totals = recorder.totals();

		assertThat(totals.cliCalls()).isEqualTo(1);
		assertThat(totals.httpCalls()).isEqualTo(1);
		assertThat(totals.total()).isEqualTo(3);
		assertThat(totals.spend().tokensIn()).isEqualTo(30);
		assertThat(totals.spend().costUsd()).isEqualTo(0.5, org.assertj.core.data.Offset.offset(1e-9));
		assertThat(totals.firstDay()).isEqualTo(TODAY);
		assertThat(totals.lastDay()).isEqualTo(TODAY);
	}

	@Test
	@DisplayName("a durable all-time tally wins over the in-memory one")
	void durableTotalsWin() {
		UsageRecorder recorder = UsageRecorder.inMemory(FIXED);
		recorder.record(UsageRecorder.Kind.CLI, "whoami", "status");
		recorder.readTotalsFrom(() -> new UsageRecorder.Totals(LocalDate.of(2026, 5, 1), TODAY,
				900, 10, 40, new UsageRecorder.Spend(1, 2, 3, 4, 5d)));

		assertThat(recorder.totals().cliCalls()).isEqualTo(900);
		assertThat(recorder.totals().firstDay()).isEqualTo(LocalDate.of(2026, 5, 1));
	}

	@Test
	@DisplayName("nothing recorded at all reports no span")
	void emptyTotalsHaveNoSpan() {
		assertThat(UsageRecorder.inMemory(FIXED).totals().isEmpty()).isTrue();
		assertThat(UsageRecorder.inMemory(FIXED).totals().firstDay()).isNull();
	}

	@Test
	@DisplayName("figures travel on the event, so a sink can persist them")
	void eventsCarryFigures() {
		List<UsageRecorder.Event> written = new ArrayList<>();
		new UsageRecorder(FIXED, written::add).record(UsageRecorder.Kind.API, "m", "chat",
				Map.of(UsageRecorder.TOKENS_IN, 12));

		assertThat(written).singleElement().satisfies(event ->
				assertThat(event.figures()).containsEntry(UsageRecorder.TOKENS_IN, 12));
	}

	@Test
	@DisplayName("concurrent recording loses no counts")
	void concurrentRecordingIsExact() throws Exception {
		// The monitor, the chat poller and a tool call can all be in flight at once.
		UsageRecorder recorder = UsageRecorder.inMemory(FIXED);
		int threads = 8;
		int perThread = 250;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);

		for (int i = 0; i < threads; i++) {
			pool.submit(() -> {
				start.await();
				for (int call = 0; call < perThread; call++) {
					recorder.record(UsageRecorder.Kind.CLI, "broker holdings", "monitor");
				}
				return null;
			});
		}
		start.countDown();
		pool.shutdown();
		assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();

		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.CLI))
				.isEqualTo((long) threads * perThread);
	}
}
