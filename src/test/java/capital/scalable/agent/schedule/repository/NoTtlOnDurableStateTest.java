package capital.scalable.agent.schedule.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import com.mongodb.client.model.IndexOptions;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.schedule.entity.AlertStateEntity;
import capital.scalable.agent.schedule.entity.ExtremeStateEntity;
import capital.scalable.agent.schedule.entity.CycleStateEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the collections where expiry would be a correctness bug rather than housekeeping.
 *
 * <p>Snapshots and usage events are safe to age out; these are not:
 *
 * <ul>
 * <li><b>alert state</b> — the re-alert gates measure movement from the last alert fired, so
 * losing it re-fires alerts the user has already seen.
 * <li><b>cycle state</b> — it is the timestamp a later run compares against to notice cycles were
 * missed while the machine slept.
 * <li><b>lot ledger</b> — FIFO matches each sale against the oldest still-open buys, so expiring
 * old lots destroys the cost basis of long-held positions and silently misstates realized P/L.
 * </ul>
 *
 * <p>A TTL index added to any of them would look like ordinary retention tidying and would be
 * almost impossible to attribute later, which is why it fails the build here.
 */
@DisplayName("no TTL on state that must never expire")
class NoTtlOnDurableStateTest {

	private static final String DATABASE = "agent_ttl_guard_test";

	/** Collections whose contents are load-bearing forever. */
	private static final List<String> MUST_NOT_EXPIRE = List.of(
			AlertStateEntity.COLLECTION,
			CycleStateEntity.COLLECTION,
			// An expired high would re-fire as a fresh record the day the price next moved.
			ExtremeStateEntity.COLLECTION,
			"lot_ledger");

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

	@Test
	@DisplayName("writing state creates no expiring index on it")
	void noExpiryIndexIsCreated() {
		new MongoAlertStateRepository(mongo.repository(AlertStateDocumentRepository.class))
				.save(AlertState.of(
						Map.of(new AlertKey("ISIN", AlertKey.Kind.SELL), new BigDecimal("12.5"))));
		new MongoCycleStateRepository(mongo.repository(CycleStateDocumentRepository.class))
				.recordCompleted(Instant.now());

		for (String collection : MUST_NOT_EXPIRE) {
			for (Document index : mongo.template().getCollection(collection).listIndexes()) {
				assertThat(index.containsKey("expireAfterSeconds"))
						.as("%s carries a TTL index (%s) — expiring it corrupts agent behaviour, "
								+ "not just storage", collection, index.get("name"))
						.isFalse();
			}
		}
	}

	@Test
	@DisplayName("the guard would actually catch a TTL — it is not vacuously true")
	void guardDetectsATtl() {
		// Without this, the test above passes on an empty database and proves nothing.
		String collection = AlertStateEntity.COLLECTION;
		mongo.template().getCollection(collection).insertOne(new Document("_id", "probe"));
		mongo.template().getCollection(collection).createIndex(new Document("createdAt", 1),
				new IndexOptions().expireAfter(60L, TimeUnit.SECONDS));

		boolean sawTtl = false;
		for (Document index : mongo.template().getCollection(collection).listIndexes()) {
			sawTtl |= index.containsKey("expireAfterSeconds");
		}
		assertThat(sawTtl).as("listIndexes did not report a TTL that was just created").isTrue();
	}
}
