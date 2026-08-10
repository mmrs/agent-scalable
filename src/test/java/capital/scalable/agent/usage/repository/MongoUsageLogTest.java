package capital.scalable.agent.usage.repository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import capital.scalable.agent.usage.UsageRecorder;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A tally that resets on restart reads as a quiet day rather than as a lost count.
 */
@DisplayName("usage survives a restart")
class MongoUsageLogTest {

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

	@Test
	@DisplayName("counts recorded by one process are visible to the next")
	void countsSurvive() {
		UsageRecorder first = MongoUsageLog.recorderFor(template, FIXED);
		first.record(UsageRecorder.Kind.CLI, "broker holdings", "status");
		first.record(UsageRecorder.Kind.CLI, "whoami", "status");

		// A fresh recorder, as after a restart: its in-memory counters are empty.
		UsageRecorder second = MongoUsageLog.recorderFor(template, FIXED);

		assertThat(second.countFor(TODAY, UsageRecorder.Kind.CLI)).isEqualTo(2);
	}

	@Test
	@DisplayName("kinds are counted separately")
	void kindsAreSeparate() {
		UsageRecorder recorder = MongoUsageLog.recorderFor(template, FIXED);
		recorder.record(UsageRecorder.Kind.CLI, "broker holdings", "status");
		recorder.record(UsageRecorder.Kind.HTTP, "sendMessage", "monitor");

		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.CLI)).isEqualTo(1);
		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.HTTP)).isEqualTo(1);
		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.API)).isZero();
	}

	@Test
	@DisplayName("token counts and cost survive a restart the same way the call counts do")
	void spendSurvives() {
		UsageRecorder first = MongoUsageLog.recorderFor(template, FIXED);
		first.record(UsageRecorder.Kind.API, "claude-opus-5", "chat",
				java.util.Map.of(UsageRecorder.TOKENS_IN, 9_600, UsageRecorder.TOKENS_OUT, 2_540,
						UsageRecorder.CACHE_READ_TOKENS, 1_200,
						UsageRecorder.CACHE_WRITE_TOKENS, 300,
						UsageRecorder.COST_USD, 0.0125));
		first.record(UsageRecorder.Kind.API, "claude-opus-5", "chat",
				java.util.Map.of(UsageRecorder.TOKENS_IN, 400, UsageRecorder.TOKENS_OUT, 60,
						UsageRecorder.COST_USD, 0.002));

		UsageRecorder second = MongoUsageLog.recorderFor(template, FIXED);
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
		UsageRecorder recorder = MongoUsageLog.recorderFor(template, FIXED);
		recorder.record(UsageRecorder.Kind.API, "claude-opus-5", "chat");

		assertThat(recorder.countFor(TODAY, UsageRecorder.Kind.API)).isEqualTo(1);
		assertThat(MongoUsageLog.recorderFor(template, FIXED).spendFor(TODAY).isEmpty()).isTrue();
	}

	@Test
	@DisplayName("spend is per day, so yesterday's tokens are not today's")
	void spendIsPerDay() {
		MongoUsageLog.recorderFor(template, FIXED).record(UsageRecorder.Kind.API, "m", "chat",
				java.util.Map.of(UsageRecorder.TOKENS_IN, 100));

		assertThat(new MongoUsageLog(template).spendFor(TODAY.minusDays(1)).isEmpty()).isTrue();
	}

	@Test
	@DisplayName("every event carries the field the TTL is built on")
	void eventsCanExpire() {
		// Without recordedAt the document never expires, and the one collection that is safe to
		// age out would grow forever instead.
		MongoUsageLog.recorderFor(template, FIXED)
				.record(UsageRecorder.Kind.CLI, "whoami", "status");

		assertThat(template.getCollection(MongoUsageLog.COLLECTION).find().first())
				.satisfies(document -> assertThat(document.get("recordedAt")).isNotNull());
	}

	@Test
	@DisplayName("a write failure never surfaces to the caller")
	void writeFailureIsSwallowed() {
		// The whole point of telemetry being best effort: a database problem must not become a
		// failed broker call.
		MongoTemplate broken = new MongoTemplate(
				MongoClients.create("mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=50"), "nope");
		UsageRecorder recorder = MongoUsageLog.recorderFor(broken, FIXED);

		assertThatCode(() -> recorder.record(UsageRecorder.Kind.CLI, "whoami", "status"))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("an unreachable store reports zero rather than failing a status read")
	void unreachableReadsZero() {
		MongoTemplate broken = new MongoTemplate(
				MongoClients.create("mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=50"), "nope");

		assertThat(new MongoUsageLog(broken).countFor(TODAY, UsageRecorder.Kind.CLI)).isZero();
	}
}
