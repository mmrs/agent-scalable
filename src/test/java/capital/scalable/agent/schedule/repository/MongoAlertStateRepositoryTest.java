package capital.scalable.agent.schedule.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.schedule.entity.AlertStateEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The alert memory against a real database, after the move to Spring Data.
 *
 * <p>Three pins. A document written by the hand-rolled implementation reads back unchanged; what
 * is written is still {@code Decimal128}, not a string or a double; and a wrong-typed value still
 * fails the load rather than being quietly converted — the strictness that lets
 * {@code AlertJournalService} refuse a cycle instead of reading a number that is not the number.
 */
@DisplayName("alert memory in MongoDB")
class MongoAlertStateRepositoryTest {

	private static final String DATABASE = "agent_alert_state_test";

	private static MongoTestSupport.Handle mongo;

	private static MongoAlertStateRepository alerts;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		if (mongo != null) {
			alerts = new MongoAlertStateRepository(mongo.repository(AlertStateDocumentRepository.class));
		}
	}

	@AfterAll
	static void cleanUp() {
		if (mongo != null) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		assumeTrue(mongo != null, "no Docker — skipping");
		mongo.dropDatabase();
	}

	@Test
	@DisplayName("a document written by the hand-rolled implementation reads back unchanged")
	void oldFormatStillReads() {
		// Exactly what the MongoOperations-based implementation wrote: no _class hints anywhere.
		mongo.template().getCollection(AlertStateEntity.COLLECTION).insertOne(new Document("_id", "current")
				.append("readings", List.of(
						new Document("isin", "US0378331005").append("action", "SELL")
								.append("value", new Decimal128(new BigDecimal("12.5"))))));

		AlertState restored = alerts.load();
		assertThat(restored.readings()).containsEntry(
				new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("12.5"));
	}

	@Test
	@DisplayName("what is written is Decimal128 — never a string, never a double")
	void writesDecimal128() {
		alerts.save(AlertState.of(Map.of(
				new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("12.5"))));

		Document stored = mongo.template().getCollection(AlertStateEntity.COLLECTION)
				.find(new Document("_id", "current")).first();
		Object value = stored.getList("readings", Document.class).get(0).get("value");
		assertThat(value).as("a BigDecimal round-tripped through another type stops being "
				+ "the number").isInstanceOf(Decimal128.class);
	}

	@Test
	@DisplayName("a wrong-typed value fails the load rather than being quietly converted")
	void wrongTypeRefusesToLoad() {
		mongo.template().getCollection(AlertStateEntity.COLLECTION).insertOne(new Document("_id", "current")
				.append("readings", List.of(
						new Document("isin", "US0378331005").append("action", "SELL")
								.append("value", 12.5d))));

		assertThatThrownBy(() -> alerts.load())
				.as("a double is not the number — refusing the cycle beats re-alerting from a "
						+ "rounded value")
				.isInstanceOf(RuntimeException.class);
	}

	@Test
	@DisplayName("a save replaces the set — a dropped key does not survive in the store")
	void saveReplacesWholesale() {
		alerts.save(AlertState.of(Map.of(
				new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("12.5"),
				new AlertKey("US4581401001", AlertKey.Kind.BUY), new BigDecimal("-11.0"))));
		alerts.save(AlertState.of(Map.of(
				new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("13.0"))));

		AlertState restored = alerts.load();
		assertThat(restored.readings()).hasSize(1)
				.containsEntry(new AlertKey("US0378331005", AlertKey.Kind.SELL),
						new BigDecimal("13.0"));
	}
}
