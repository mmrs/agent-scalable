package capital.scalable.agent.store;

import java.time.Duration;
import java.time.LocalTime;
import java.util.List;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import capital.scalable.agent.config.AgentProperties;
import org.springframework.data.mongodb.core.MongoOperations;
import capital.scalable.agent.config.VerdictProperties;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Retention must come from configuration and must reach only the collections that may expire.
 */
@DisplayName("retention indexes")
class RetentionIndexesTest {

	private static final String URI = "mongodb://127.0.0.1:27017";

	private static final String DATABASE = "agent_retention_index_test";

	private static MongoClient client;

	private static MongoTemplate template;

	private static boolean reachable;

	@BeforeAll
	static void connect() {
		try {
			client = MongoClients.create(URI + "/?serverSelectionTimeoutMS=1500");
			template = new MongoTemplate(client, DATABASE);
			template.getCollectionNames();
			reachable = true;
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
		assumeTrue(reachable, "no MongoDB on " + URI + " — skipping retention index checks");
		template.getDb().drop();
	}

	private static AgentProperties properties(Duration usageRetention) {
		return new AgentProperties(
				new VerdictProperties(null, null, null, null, null, null, null),
				new AgentProperties.MonitorProperties(Duration.ofMinutes(1), Duration.ofDays(90)),
				new AgentProperties.MarketHoursProperties("Europe/Berlin",
						LocalTime.of(7, 30), LocalTime.of(23, 0), List.of()),
				new AgentProperties.WatchProperties(true, new java.math.BigDecimal("5"), new java.math.BigDecimal("3")),
				new AgentProperties.ReportProperties("output", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", 2),
				new AgentProperties.UsageProperties(usageRetention), java.util.List.of());
	}

	private static void assumeReachable() {
		org.junit.jupiter.api.Assumptions.assumeTrue(reachable, "local MongoDB not reachable");
	}

	private static Document ttlIndexOn(String collection) {
		for (Document index : template.getCollection(collection).listIndexes()) {
			if (index.containsKey("expireAfterSeconds")) {
				return index;
			}
		}
		return null;
	}

	@Test
	@DisplayName("the window comes from configuration, not from a literal")
	void windowComesFromConfiguration() {
		new RetentionIndexes(template, properties(Duration.ofDays(45))).apply();

		Document ttl = ttlIndexOn(RetentionIndexes.USAGE_EVENTS);
		assertThat(ttl).as("no TTL index created on snapshots").isNotNull();
		assertThat(((Number) ttl.get("expireAfterSeconds")).longValue())
				.isEqualTo(Duration.ofDays(45).toSeconds());
	}

	@Test
	@DisplayName("changing the configured window changes the index, with no changelog to author")
	void windowIsUpdatedInPlace() {
		new RetentionIndexes(template, properties(Duration.ofDays(45))).apply();
		new RetentionIndexes(template, properties(Duration.ofDays(90))).apply();

		assertThat(((Number) ttlIndexOn(RetentionIndexes.USAGE_EVENTS).get("expireAfterSeconds"))
				.longValue()).isEqualTo(Duration.ofDays(90).toSeconds());
	}

	@Test
	@DisplayName("the day/kind reads are served by an index, not a collection scan")
	void queryIndexIsCreated() {
		new RetentionIndexes(template, properties(Duration.ofDays(90))).apply();

		boolean present = false;
		for (Document index : template.getCollection(RetentionIndexes.USAGE_EVENTS).listIndexes()) {
			Document key = index.get("key", Document.class);
			present |= key != null && key.containsKey("day") && key.containsKey("kind");
		}
		assertThat(present)
				.as("countFor/spendFor query by day and kind; without an index every read scans "
						+ "the whole retention window")
				.isTrue();
	}

	@Test
	@DisplayName("applying twice is idempotent")
	void applyingTwiceIsIdempotent() {
		RetentionIndexes indexes = new RetentionIndexes(template, properties(Duration.ofDays(90)));
		indexes.apply();
		indexes.apply();

		long ttlIndexes = 0;
		for (Document index : template.getCollection(RetentionIndexes.USAGE_EVENTS).listIndexes()) {
			ttlIndexes += index.containsKey("expireAfterSeconds") ? 1 : 0;
		}
		assertThat(ttlIndexes).isEqualTo(1);
	}

	@Test
	@DisplayName("state that must never expire is not declared for retention")
	void durableStateIsNotDeclared() {
		List<String> declared = new RetentionIndexes(template, properties(Duration.ofDays(90)))
				.declared().stream().map(RetentionIndexes.Retention::collection).toList();

		assertThat(declared).doesNotContain(
				MongoAlertStateRepository.COLLECTION,
				MongoCycleStateRepository.COLLECTION,
				"lot_ledger");
	}

	@Test
	@DisplayName("applying retention creates no index on the durable collections")
	void durableCollectionsStayUntouched() {
		new MongoCycleStateRepository(template).recordCompleted(java.time.Instant.now());
		new RetentionIndexes(template, properties(Duration.ofDays(90))).apply();

		assertThat(ttlIndexOn(MongoCycleStateRepository.COLLECTION)).isNull();
	}

	@Test
	@DisplayName("the declared collection is one the server actually writes")
	void declaresOnlyCollectionsThatExist() {
		// The defect this pins: retention was declared for "snapshots", which nothing in this
		// server ever writes, while usage_events — the only collection that grows without bound —
		// had none. A window applied to a collection that does not exist reads, in every log and
		// every test, exactly like a window that works.
		List<String> declared = new RetentionIndexes(template, properties(Duration.ofDays(90)))
				.declared().stream().map(RetentionIndexes.Retention::collection).toList();

		assertThat(declared).containsExactly(MongoUsageLog.COLLECTION);
	}

	@Test
	@DisplayName("a database that refuses the change is reported, not fatal")
	void refusalIsSurvivableAndLoud() {
		MongoOperations refusing = mock(MongoOperations.class);
		given(refusing.getCollection(anyString())).willThrow(new IllegalStateException("not permitted"));

		// Housekeeping must not stop the monitor; the failure that matters is the silent one.
		assertThatCode(() -> new RetentionIndexes(refusing, properties(Duration.ofDays(90)))
				.applyAndReport()).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("a database that has never been written still gets its window")
	void appliesToAFreshDatabase() {
		// The case every deployment starts in, and the one the other tests missed: they write
		// something first, so the collection already exists. Creating an index on a namespace that
		// has never been touched is accepted, sends no command, and creates nothing — retention
		// reported success and expired nothing, which on a capped cluster is the failure that
		// eventually matters.
		assumeReachable();
		String fresh = "agent_fresh_db_" + Math.abs(RetentionIndexesTest.class.hashCode());
		MongoTemplate isolated = new MongoTemplate(client, fresh);
		try {
			new RetentionIndexes(isolated, properties(Duration.ofDays(90))).apply();

			Document ttl = null;
			for (Document index : isolated.getCollection(MongoUsageLog.COLLECTION).listIndexes()) {
				if (index.containsKey("expireAfterSeconds")) {
					ttl = index;
				}
			}
			assertThat(ttl).as("no TTL index exists on a fresh database").isNotNull();
			assertThat(((Number) ttl.get("expireAfterSeconds")).longValue())
					.isEqualTo(Duration.ofDays(90).toSeconds());
		}
		finally {
			client.getDatabase(fresh).drop();
		}
	}
}
