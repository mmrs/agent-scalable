package capital.scalable.agent.usage.repository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.usage.UsageRecorder;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A tally that resets on restart reads as a quiet day rather than as a lost count.
 */
@DisplayName("usage survives a restart")
class MongoUsageEventRepositoryTest {

	private static final String URI = capital.scalable.agent.BaseIT.mongoConnectionString();

	private static final String DATABASE = "agent_usage_log_test";

	private static final Clock FIXED =
			Clock.fixed(Instant.parse("2026-08-09T10:00:00Z"), ZoneOffset.UTC);

	private static final LocalDate TODAY = LocalDate.of(2026, 8, 9);

	private static MongoClient client;

	private static MongoTemplate template;

	private static boolean reachable;

	@BeforeAll
	static void connect() {
		try {
			client = MongoClients.create(URI + "/?serverSelectionTimeoutMS=1500");
			template = new MongoTemplate(client, DATABASE);
			template.getCollectionNames();
			reachable = capital.scalable.agent.BaseIT.mongoAvailable();
		}
		catch (RuntimeException ex) {
			reachable = false;
		}
	}

	@AfterAll
	static void cleanUp() {
		if (client != null) {
			if (reachable) {
				client.getDatabase(DATABASE).drop();
			}
			client.close();
		}
	}

	@BeforeEach
	void requireMongo() {
		assumeTrue(reachable, "no MongoDB — skipping durable usage checks");
		template.getDb().drop();
	}

	private static UsageEventDocumentRepository broken() {
		return new MongoRepositoryFactory(new MongoTemplate(
				MongoClients.create("mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=50"), "nope"))
				.getRepository(UsageEventDocumentRepository.class);
	}

	private static UsageEventDocumentRepository documents() {
		return new MongoRepositoryFactory(template)
				.getRepository(UsageEventDocumentRepository.class);
	}

	@Test
	@DisplayName("counts recorded by one process are visible to the next")
	void countsSurvive() {
		UsageRecorder first = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		first.record(UsageRecorder.Kind.CLI, "broker holdings", "status");
		first.record(UsageRecorder.Kind.CLI, "whoami", "status");

		// A fresh recorder, as after a restart: its in-memory counters are empty.
		UsageRecorder second = MongoUsageEventRepository.recorderFor(documents(), FIXED);

		assertThat(second.countFor(TODAY, UsageRecorder.Kind.CLI)).isEqualTo(2);
	}

	@Test
	@DisplayName("kinds are counted separately")
	void kindsAreSeparate() {
		UsageRecorder recorder = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		recorder.record(UsageRecorder.Kind.CLI, "broker holdings", "status");
		recorder.record(UsageRecorder.Kind.HTTP, "sendMessage", "monitor");

		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.CLI)).isEqualTo(1);
		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.HTTP)).isEqualTo(1);
		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.API)).isZero();
	}

	@Test
	@DisplayName("token counts and cost survive a restart the same way the call counts do")
	void spendSurvives() {
		UsageRecorder first = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		first.record(UsageRecorder.Kind.API, "claude-opus-5", "chat",
				java.util.Map.of(UsageRecorder.TOKENS_IN, 9_600, UsageRecorder.TOKENS_OUT, 2_540,
						UsageRecorder.CACHE_READ_TOKENS, 1_200,
						UsageRecorder.CACHE_WRITE_TOKENS, 300,
						UsageRecorder.COST_USD, 0.0125));
		first.record(UsageRecorder.Kind.API, "claude-opus-5", "chat",
				java.util.Map.of(UsageRecorder.TOKENS_IN, 400, UsageRecorder.TOKENS_OUT, 60,
						UsageRecorder.COST_USD, 0.002));

		UsageRecorder second = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		UsageRecorder.Spend spend = second.spendFor(TODAY);

		assertThat(spend.tokensIn()).isEqualTo(10_000);
		assertThat(spend.tokensOut()).isEqualTo(2_600);
		assertThat(spend.cacheReadTokens()).isEqualTo(1_200);
		assertThat(spend.cacheWriteTokens()).isEqualTo(300);
		assertThat(spend.costUsd()).isEqualTo(0.0145, org.assertj.core.data.Offset.offset(1e-9));
	}

	@Test
	@DisplayName("a call with no figures is still counted, and adds nothing to the spend")
	void unpricedCallStillCounts() {
		UsageRecorder recorder = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		recorder.record(UsageRecorder.Kind.API, "claude-opus-5", "chat");

		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.API)).isEqualTo(1);
		assertThat(MongoUsageEventRepository.recorderFor(documents(), FIXED).spendFor(TODAY).isEmpty()).isTrue();
	}

	@Test
	@DisplayName("spend is per day, so yesterday's tokens are not today's")
	void spendIsPerDay() {
		MongoUsageEventRepository.recorderFor(documents(), FIXED).record(UsageRecorder.Kind.API, "m", "chat",
				java.util.Map.of(UsageRecorder.TOKENS_IN, 100));

		assertThat(new MongoUsageEventRepository(documents()).spendFor(TODAY.minusDays(1)).isEmpty()).isTrue();
	}

	@Test
	@DisplayName("every event carries the field the TTL is built on")
	void eventsCanExpire() {
		// Without recordedAt the document never expires, and the one collection that is safe to
		// age out would grow forever instead.
		MongoUsageEventRepository.recorderFor(documents(), FIXED)
				.record(UsageRecorder.Kind.CLI, "whoami", "status");

		assertThat(template.getCollection("usage_events").find().first())
				.satisfies(document -> assertThat(document.get("recordedAt")).isNotNull());
	}

	@Test
	@DisplayName("a write failure never surfaces to the caller")
	void writeFailureIsSwallowed() {
		// The whole point of telemetry being best effort: a database problem must not become a
		// failed broker call.
		UsageRecorder recorder = MongoUsageEventRepository.recorderFor(broken(), FIXED);

		assertThatCode(() -> recorder.record(UsageRecorder.Kind.CLI, "whoami", "status"))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("an unreachable store reports zero rather than failing a status read")
	void unreachableReadsZero() {
		assertThat(new MongoUsageEventRepository(broken()).countFor(TODAY, UsageRecorder.Kind.CLI))
				.isZero();
	}

	@Test
	@DisplayName("the all-time tally spans every day, not only today")
	void totalsSpanEveryDay() {
		Clock yesterday = Clock.fixed(Instant.parse("2026-08-08T10:00:00Z"), ZoneOffset.UTC);
		MongoUsageEventRepository.recorderFor(documents(), yesterday)
				.record(UsageRecorder.Kind.CLI, "broker holdings", "status");
		UsageRecorder today = MongoUsageEventRepository.recorderFor(documents(), FIXED);
		today.record(UsageRecorder.Kind.CLI, "whoami", "status");
		today.record(UsageRecorder.Kind.API, "claude-opus-5", "chat",
				java.util.Map.of(UsageRecorder.TOKENS_IN, 700, UsageRecorder.COST_USD, 0.01));

		UsageRecorder.Totals totals = new MongoUsageEventRepository(documents()).totals();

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
		UsageRecorder.Totals totals = new MongoUsageEventRepository(documents()).totals();

		assertThat(totals.isEmpty()).isTrue();
		assertThat(totals.firstDay()).isNull();
		assertThat(totals.lastDay()).isNull();
	}

	@Test
	@DisplayName("an unreachable store reports an empty total rather than failing")
	void unreachableTotalsAreEmpty() {
		assertThat(new MongoUsageEventRepository(broken()).totals())
				.isEqualTo(UsageRecorder.Totals.NONE);
	}

	@Test
	@DisplayName("the aggregation pipeline names every figure the recorder knows")
	void aggregationCoversAllFigures() throws NoSuchMethodException {
		// The annotation cannot reference UsageRecorder.FIGURES, so this is the pin that keeps
		// the two lists from drifting: a figure added there but not here would silently sum to
		// zero while looking covered.
		String pipeline = String.join(" ", UsageEventDocumentRepository.class
				.getMethod("sumFor", String.class)
				.getAnnotation(org.springframework.data.mongodb.repository.Aggregation.class)
				.pipeline());
		assertThat(UsageRecorder.FIGURES)
				.allSatisfy(figure -> assertThat(pipeline).contains("'$" + figure + "'"));
	}

	@Test
	@DisplayName("the all-time pipeline names them too, so the two cannot drift apart")
	void allTimeAggregationCoversAllFigures() throws NoSuchMethodException {
		String pipeline = String.join(" ", UsageEventDocumentRepository.class
				.getMethod("sumAll")
				.getAnnotation(org.springframework.data.mongodb.repository.Aggregation.class)
				.pipeline());
		assertThat(UsageRecorder.FIGURES)
				.allSatisfy(figure -> assertThat(pipeline).contains("'$" + figure + "'"));
	}
}
