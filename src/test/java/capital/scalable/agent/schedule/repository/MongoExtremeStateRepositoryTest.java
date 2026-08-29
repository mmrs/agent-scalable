package capital.scalable.agent.schedule.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.Objects;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.engine.service.ExtremeTrackerService;
import capital.scalable.agent.schedule.entity.ExtremeStateEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The extremes against a real database, after the move to Spring Data.
 *
 * <p>Two format pins and one behavioural one. Figures stay strings — a {@code BigDecimal}
 * round-tripped through a double is how a price stops being the price — and a document written by
 * the hand-rolled implementation reads back unchanged.
 *
 * <p>Forgetting stays part of saving, or a pruned instrument resurrects on the next load with an
 * extreme nothing maintains.
 */
@DisplayName("extremes in MongoDB")
class MongoExtremeStateRepositoryTest {

	private static final String DATABASE = "agent_extreme_state_test";

	private static MongoTestSupport.Handle mongo;

	private static MongoExtremeStateRepository extremes;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		extremes = new MongoExtremeStateRepository(mongo.repository(ExtremeStateDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.dropDatabase();
	}

	private static ExtremeTrackerService.Extreme extreme(String high, String low) {
		Instant now = Instant.parse("2026-08-12T09:00:00Z");
		return new ExtremeTrackerService.Extreme(new BigDecimal(high), now, new BigDecimal(low),
				now);
	}

	@Test
	@DisplayName("a document written by the hand-rolled implementation reads back unchanged")
	void oldFormatStillReads() {
		// Exactly what the MongoOperations-based implementation wrote: strings, dates, no _class.
		mongo.template().getCollection(ExtremeStateEntity.COLLECTION).insertOne(
				new Document("_id", "US0378331005")
						.append("high", "241.573")
						.append("whenHigh", Date.from(Instant.parse("2026-08-01T15:30:00Z")))
						.append("low", "198.20")
						.append("whenLow", Date.from(Instant.parse("2026-07-01T14:00:00Z"))));

		Map<String, ExtremeTrackerService.Extreme> restored = extremes.load();
		assertThat(restored.get("US0378331005").high()).isEqualTo(new BigDecimal("241.573"));
		assertThat(restored.get("US0378331005").low()).isEqualTo(new BigDecimal("198.20"));
		assertThat(restored.get("US0378331005").whenHigh())
				.isEqualTo(Instant.parse("2026-08-01T15:30:00Z"));
	}

	@Test
	@DisplayName("figures are stored as strings — a price never round-trips through a double")
	void figuresStayStrings() {
		extremes.save(Map.of(), Map.of("US0378331005", extreme("241.573", "198.20")));

		Document stored = mongo.template().getCollection(ExtremeStateEntity.COLLECTION)
				.find(new Document("_id", "US0378331005")).first();
		assertThat(stored.get("high")).isInstanceOf(String.class).isEqualTo("241.573");
		assertThat(stored.get("low")).isInstanceOf(String.class).isEqualTo("198.20");
	}

	@Test
	@DisplayName("forgetting is part of saving")
	void saveForgetsWhatIsAbsent() {
		Map<String, ExtremeTrackerService.Extreme> both = Map.of(
				"US0378331005", extreme("241.573", "198.20"),
				"US4581401001", extreme("35.10", "18.84"));
		extremes.save(Map.of(), both);
		extremes.save(both, Map.of("US0378331005", extreme("242.00", "198.20")));

		Map<String, ExtremeTrackerService.Extreme> restored = extremes.load();
		assertThat(restored).containsOnlyKeys("US0378331005");
		assertThat(restored.get("US0378331005").high()).isEqualTo(new BigDecimal("242.00"));
	}

	@Test
	@DisplayName("a half-known extreme survives the round trip with its gaps intact")
	void nullsSurvive() {
		Instant now = Instant.parse("2026-08-12T09:00:00Z");
		extremes.save(Map.of(), Map.of("US0378331005",
				new ExtremeTrackerService.Extreme(new BigDecimal("241.573"), now, null, null)));

		ExtremeTrackerService.Extreme restored = extremes.load().get("US0378331005");
		assertThat(restored.high()).isEqualTo(new BigDecimal("241.573"));
		assertThat(restored.low()).as("an absent low must not come back as zero").isNull();
		assertThat(restored.whenLow()).isNull();
	}

	/**
	 * A record is rare; rewriting every instrument every minute was not.
	 *
	 * <p>On 27.08.2026 that write timed out replicating on a shared Atlas cluster and took a whole
	 * monitor cycle with it — verdicts, alerts and price capture — for a write the primary had
	 * already applied.
	 */
	@Test
	@DisplayName("an unchanged extreme costs no write")
	void unchangedExtremesAreNotRewritten() {
		Map<String, ExtremeTrackerService.Extreme> held =
				Map.of("US0378331005", extreme("241.573", "198.20"));
		extremes.save(Map.of(), held);

		Document before = mongo.template().getCollection(ExtremeStateEntity.COLLECTION)
				.find(new Document("_id", "US0378331005")).first();
		assertThat(before).isNotNull();

		// The same map again: nothing moved, so nothing may be written.
		mongo.template().getCollection(ExtremeStateEntity.COLLECTION).updateOne(
				new Document("_id", "US0378331005"),
				new Document("$set", new Document("high", "SENTINEL")));
		extremes.save(held, held);

		Document after = mongo.template().getCollection(ExtremeStateEntity.COLLECTION)
				.find(new Document("_id", "US0378331005")).first();
		assertThat(after).isNotNull();
		assertThat(after.get("high"))
				.as("a rewrite would have restored the real figure over the sentinel")
				.isEqualTo("SENTINEL");
	}

	@Test
	@DisplayName("a moved extreme is written, and only it")
	void onlyTheMovedExtremeIsWritten() {
		Map<String, ExtremeTrackerService.Extreme> before = Map.of(
				"US0378331005", extreme("241.573", "198.20"),
				"US4581401001", extreme("35.10", "18.84"));
		extremes.save(Map.of(), before);

		mongo.template().getCollection(ExtremeStateEntity.COLLECTION).updateOne(
				new Document("_id", "US4581401001"),
				new Document("$set", new Document("high", "SENTINEL")));

		extremes.save(before, Map.of(
				"US0378331005", extreme("999.00", "198.20"),
				"US4581401001", extreme("35.10", "18.84")));

		var collection = mongo.template().getCollection(ExtremeStateEntity.COLLECTION);
		assertThat(collection.find(new Document("_id", "US0378331005")).first().get("high"))
				.isEqualTo("999.00");
		assertThat(collection.find(new Document("_id", "US4581401001")).first().get("high"))
				.as("untouched, so never rewritten")
				.isEqualTo("SENTINEL");
	}
}
