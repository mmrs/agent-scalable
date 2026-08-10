package capital.scalable.agent.migrations;

import java.util.ArrayList;
import java.util.List;

import capital.scalable.agent.usage.entity.UsageEvent;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import org.bson.Document;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The migration path against a real database: {@code M001} resolves {@link UsageEvent}'s
 * annotations — including the TTL window read from configuration through the placeholder — and
 * applies them. A full context is booted because that resolution needs the property environment;
 * a hand-built {@code MongoTemplate} would silently skip the placeholder and pass wrongly.
 *
 * <p>{@code mongock.enabled} is false under test, so the runner itself does not fire here; the
 * migration is exercised directly, which also proves a migration is an ordinary object with no
 * hidden runner dependency.
 *
 * <p>Skipped, not failed, when no local MongoDB is reachable. Uses a throwaway database.
 */
@SpringBootTest(properties = { "agent.monitor.enabled=false", "agent.broker.fixtures=" })
@DisplayName("schema migrations")
class SchemaChangelogTest {

	private static boolean reachable;

	@BeforeAll
	static void probe() {
		try (MongoClient client = MongoClients.create(
				capital.scalable.agent.BaseIT.mongoConnectionString() + "/?serverSelectionTimeoutMS=1500")) {
			client.getDatabase("admin").listCollectionNames().first();
			reachable = capital.scalable.agent.BaseIT.mongoAvailable();
		}
		catch (RuntimeException ex) {
			reachable = false;
		}
	}

	@DynamicPropertySource
	static void mongo(DynamicPropertyRegistry registry) {
		registry.add("spring.mongodb.uri",
				() -> capital.scalable.agent.BaseIT.mongoConnectionString() + "/agent_schema_changelog_test");
		registry.add("spring.mongodb.database", () -> "agent_schema_changelog_test");
	}

	@Autowired
	private MongoTemplate mongo;

	@Autowired
	private capital.scalable.agent.config.AgentProperties properties;

	@BeforeEach
	void requireMongoAndStartClean() {
		assumeTrue(reachable, "no MongoDB on 127.0.0.1 — skipping the migration tests");
		this.mongo.getDb().drop();
	}

	private List<Document> indexes(String collection) {
		return this.mongo.getCollection(collection).listIndexes().into(new ArrayList<>());
	}

	@Test
	@DisplayName("M001 applies the entity's declared indexes, TTL window from configuration")
	void m001AppliesUsageEventIndexes() {
		new M001UsageEventsIndexes(this.mongo).changeSet();

		List<Document> indexes = indexes("usage_events");
		assertThat(indexes).anySatisfy(index -> {
			assertThat(index.getString("name")).isEqualTo("usage_events_ttl");
			assertThat(index.get("expireAfterSeconds", Number.class).longValue())
					.as("the placeholder must resolve agent.usage.retention, not a literal")
					.isEqualTo(this.properties.usage().retention().toSeconds());
		});
		assertThat(indexes).anySatisfy(index ->
				assertThat(index.getString("name")).isEqualTo("usage_events_day_kind"));
	}

	@Test
	@DisplayName("applying the same migration twice is a no-op, not a conflict")
	void applyingTwiceIsIdempotent() {
		new M001UsageEventsIndexes(this.mongo).changeSet();
		assertThatCode(() -> new M001UsageEventsIndexes(this.mongo).changeSet())
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("no entity declares a TTL on durable state")
	void noTtlOnDurableState() {
		new M001UsageEventsIndexes(this.mongo).changeSet();

		for (String collection : List.of("alert_state", "cycle_state", "extreme_state")) {
			for (Document index : indexes(collection)) {
				assertThat(index.containsKey("expireAfterSeconds"))
						.as("%s must never expire (design D10)", collection)
						.isFalse();
			}
		}
	}
}
