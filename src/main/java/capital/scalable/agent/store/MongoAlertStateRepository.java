package capital.scalable.agent.store;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

import capital.scalable.agent.engine.AlertState;

import org.bson.Document;
import org.bson.types.Decimal128;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

/**
 * Alert memory in MongoDB.
 *
 * <p>One document, replaced wholesale on every save. The readings are a set, not a log: a key
 * dropped from the state must not survive in the store, which an incremental update would allow.
 *
 * <p>No TTL index is created here, and none may be added. The re-alert gates measure movement
 * from the last alert fired, so expiring this collection would re-fire alerts the user has
 * already seen rather than merely forgetting history (design D10).
 */
public class MongoAlertStateRepository implements AlertStateRepository {

	static final String COLLECTION = "alert_state";

	/** A single document: this is one piece of state, not a collection of rows. */
	private static final String DOCUMENT_ID = "current";

	private static final String READINGS = "readings";

	private final MongoOperations mongo;

	public MongoAlertStateRepository(MongoOperations mongo) {
		this.mongo = mongo;
	}

	@Override
	public AlertState load() {
		Document stored = this.mongo.findById(DOCUMENT_ID, Document.class, COLLECTION);
		if (stored == null) {
			return AlertState.empty();
		}
		Document readings = stored.get(READINGS, Document.class);
		Map<String, BigDecimal> restored = new LinkedHashMap<>();
		if (readings != null) {
			readings.forEach((key, value) -> restored.put(decodeKey(key), toDecimal(value)));
		}
		return AlertState.of(restored);
	}

	@Override
	public void save(AlertState state) {
		Document readings = new Document();
		state.readings().forEach((key, value) ->
				readings.put(encodeKey(key), new Decimal128(value)));
		this.mongo.upsert(
				Query.query(Criteria.where("_id").is(DOCUMENT_ID)),
				new Update().set(READINGS, readings),
				COLLECTION);
	}

	private static BigDecimal toDecimal(Object value) {
		if (value instanceof Decimal128 decimal) {
			return decimal.bigDecimalValue();
		}
		// Tolerates a document written before the field type settled; never guesses a number.
		return new BigDecimal(String.valueOf(value));
	}

	/**
	 * Keys contain a literal '.', which MongoDB treats as a path separator in field names.
	 * Encoding avoids storing a key that cannot be read back under its own name.
	 */
	private static String encodeKey(String key) {
		return key.replace(".", "．");
	}

	private static String decodeKey(String key) {
		return key.replace("．", ".");
	}
}
