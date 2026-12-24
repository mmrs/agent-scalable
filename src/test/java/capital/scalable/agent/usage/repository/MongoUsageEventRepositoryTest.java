package capital.scalable.agent.usage.repository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Objects;

import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.model.UsageSpend;
import capital.scalable.agent.usage.model.UsageTotals;
import capital.scalable.agent.usage.service.UsageRecorderService;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.data.Offset.offset;

/**
 * A tally that resets on restart reads as a quiet day rather than as a lost count.
 */
@DisplayName("usage survives a restart")
class MongoUsageEventRepositoryTest {

	private static final String DATABASE = "agent_usage_log_test";

	private static final Clock FIXED =
			Clock.fixed(Instant.parse("2026-08-09T10:00:00Z"), ZoneOffset.UTC);

	private static final LocalDate TODAY = LocalDate.of(2026, 8, 9);

	private static MongoTestSupport.Handle mongo;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void startClean() {
		mongo.emptyDatabase();
	}

	private static UsageEventDocumentRepository broken() {
		return new MongoRepositoryFactory(new MongoTemplate(
				MongoClients.create("mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=50"), "nope"))
				.getRepository(UsageEventDocumentRepository.class);
	}

	private static UsageEventDocumentRepository documents() {
		return mongo.repository(UsageEventDocumentRepository.class);
	}

	@Test
	@DisplayName("counts recorded by one process are visible to the next")
	void countsSurvive() {
		UsageRecorderService first = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		first.record(UsageKind.CLI, "broker holdings", "status");
		first.record(UsageKind.CLI, "whoami", "status");

		// A fresh recorder, as after a restart: its in-memory counters are empty.
		UsageRecorderService second = MongoUsageEventRepository.recorderFor(documents(), FIXED);

		assertThat(second.countFor(TODAY, UsageKind.CLI)).isEqualTo(2);
	}

	@Test
	@DisplayName("kinds are counted separately")
	void kindsAreSeparate() {
		UsageRecorderService recorder = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		recorder.record(UsageKind.CLI, "broker holdings", "status");
		recorder.record(UsageKind.HTTP, "sendMessage", "monitor");

		assertThat(recorder.countFor(TODAY, UsageKind.CLI)).isEqualTo(1);
		assertThat(recorder.countFor(TODAY, UsageKind.HTTP)).isEqualTo(1);
		assertThat(recorder.countFor(TODAY, UsageKind.API)).isZero();
	}

	@Test
	@DisplayName("token counts and cost survive a restart the same way the call counts do")
	void spendSurvives() {
		UsageRecorderService first = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		first.record(UsageKind.API, "claude-opus-5", "chat",
				java.util.Map.of(UsageRecorderService.TOKENS_IN, 9_600, UsageRecorderService.TOKENS_OUT, 2_540,
						UsageRecorderService.CACHE_READ_TOKENS, 1_200,
						UsageRecorderService.CACHE_WRITE_TOKENS, 300,
						UsageRecorderService.COST_USD, 0.0125));
		first.record(UsageKind.API, "claude-opus-5", "chat",
				java.util.Map.of(UsageRecorderService.TOKENS_IN, 400, UsageRecorderService.TOKENS_OUT, 60,
						UsageRecorderService.COST_USD, 0.002));

		UsageRecorderService second = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		UsageSpend spend = second.spendFor(TODAY);

		assertThat(spend.tokensIn()).isEqualTo(10_000);
		assertThat(spend.tokensOut()).isEqualTo(2_600);
		assertThat(spend.cacheReadTokens()).isEqualTo(1_200);
		assertThat(spend.cacheWriteTokens()).isEqualTo(300);
		assertThat(spend.costUsd()).isEqualTo(0.0145, offset(1e-9));
	}

	@Test
	@DisplayName("a call with no figures is still counted, and the next process knows it was unpriced")
	void unpricedCallStillCounts() {
		UsageRecorderService recorder = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		recorder.record(UsageKind.API, "gemini-3.8-flash", "chat");
		recorder.record(UsageKind.CLI, "whoami", "status");

		assertThat(recorder.countFor(TODAY, UsageKind.API)).isEqualTo(1);
		UsageSpend spend = MongoUsageEventRepository.recorderFor(documents(), FIXED).spendFor(TODAY);
		// Zero dollars beside one unpriced call reads as unknown, not free; the broker call is
		// not a model call and adds nothing here.
		assertThat(spend.costUsd()).isZero();
		assertThat(spend.unpricedModelCalls()).isEqualTo(1);
		assertThat(new MongoUsageEventRepository(documents(), FIXED).totals().spend()
				.unpricedModelCalls()).isEqualTo(1);
	}

	@Test
	@DisplayName("spend is per day, so yesterday's tokens are not today's")
	void spendIsPerDay() {
		MongoUsageEventRepository.recorderFor(documents(), FIXED).record(UsageKind.API, "m", "chat",
				java.util.Map.of(UsageRecorderService.TOKENS_IN, 100));

		assertThat(new MongoUsageEventRepository(documents(), FIXED).spendFor(TODAY.minusDays(1)).isEmpty()).isTrue();
	}

	@Test
	@DisplayName("every event carries the field the TTL is built on")
	void eventsCanExpire() {
		// Without recordedAt the document never expires, and the one collection that is safe to
		// age out would grow forever instead.
		MongoUsageEventRepository.recorderFor(documents(), FIXED)
				.record(UsageKind.CLI, "whoami", "status");

		assertThat(mongo.template().getCollection("usage_events").find().first())
				.satisfies(document -> assertThat(document.get("recordedAt")).isNotNull());
	}

	@Test
	@DisplayName("a write failure never surfaces to the caller")
	void writeFailureIsSwallowed() {
		// The whole point of telemetry being best effort: a database problem must not become a
		// failed broker call.
		UsageRecorderService recorder = MongoUsageEventRepository.recorderFor(broken(), FIXED);

		assertThatCode(() -> recorder.record(UsageKind.CLI, "whoami", "status"))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("an unreachable store reports zero rather than failing a status read")
	void unreachableReadsZero() {
		assertThat(new MongoUsageEventRepository(broken(), FIXED).countFor(TODAY, UsageKind.CLI))
				.isZero();
	}

	@Test
	@DisplayName("the all-time tally spans every day, not only today")
	void totalsSpanEveryDay() {
		Clock yesterday = Clock.fixed(Instant.parse("2026-08-08T10:00:00Z"), ZoneOffset.UTC);
		MongoUsageEventRepository.recorderFor(documents(), yesterday)
				.record(UsageKind.CLI, "broker holdings", "status");
		UsageRecorderService today = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		today.record(UsageKind.CLI, "whoami", "status");
		today.record(UsageKind.API, "claude-opus-5", "chat",
				java.util.Map.of(UsageRecorderService.TOKENS_IN, 700, UsageRecorderService.COST_USD, 0.01));

		UsageTotals totals = new MongoUsageEventRepository(documents(), FIXED).totals();

		assertThat(totals.cliCalls()).isEqualTo(2);
		assertThat(totals.apiCalls()).isEqualTo(1);
		assertThat(totals.total()).isEqualTo(3);
		assertThat(totals.spend().tokensIn()).isEqualTo(700);
		assertThat(totals.firstDay()).isEqualTo(LocalDate.of(2026, 8, 8));
		assertThat(totals.lastDay()).isEqualTo(TODAY);
	}

	@Test
	@DisplayName("an empty collection reports no span rather than a day of zeroes")
	void emptyTotalsHaveNoSpan() {
		// Null days and a zero total say "nothing recorded"; a span of today saying zero would read
		// as a quiet day, which is the same confusion the durable tally exists to prevent.
		UsageTotals totals = new MongoUsageEventRepository(documents(), FIXED).totals();

		assertThat(totals.isEmpty()).isTrue();
		assertThat(totals.firstDay()).isNull();
		assertThat(totals.lastDay()).isNull();
	}

	@Test
	@DisplayName("an unreachable store reports an empty total rather than failing")
	void unreachableTotalsAreEmpty() {
		assertThat(new MongoUsageEventRepository(broken(), FIXED).totals())
				.isEqualTo(UsageTotals.NONE);
	}

	@Test
	@DisplayName("the aggregation pipeline names every figure the recorder knows")
	void aggregationCoversAllFigures() throws NoSuchMethodException {
		// The annotation cannot reference UsageRecorderService.FIGURES, so this is the pin that keeps
		// the two lists from drifting: a figure added there but not here would silently sum to
		// zero while looking covered.
		String pipeline = String.join(" ", UsageEventDocumentRepository.class
				.getMethod("sumFor", String.class)
				.getAnnotation(org.springframework.data.mongodb.repository.Aggregation.class)
				.pipeline());
		assertThat(UsageRecorderService.FIGURES)
				.allSatisfy(figure -> assertThat(pipeline).contains("'$" + figure + "'"));
	}

	@Test
	@DisplayName("the all-time pipeline names them too, so the two cannot drift apart")
	void allTimeAggregationCoversAllFigures() throws NoSuchMethodException {
		String pipeline = String.join(" ", UsageEventDocumentRepository.class
				.getMethod("sumAll")
				.getAnnotation(org.springframework.data.mongodb.repository.Aggregation.class)
				.pipeline());
		assertThat(UsageRecorderService.FIGURES)
				.allSatisfy(figure -> assertThat(pipeline).contains("'$" + figure + "'"));
	}
}
