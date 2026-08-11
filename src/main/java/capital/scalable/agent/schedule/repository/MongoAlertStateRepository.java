package capital.scalable.agent.schedule.repository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.bson.types.Decimal128;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;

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
 * <p>Readings are an array of {@code {isin, action, value}} subdocuments — {@link AlertKey}
 * mapped field for field, no composite strings. The stored field says {@code action} where the
 * model says kind; the values are identical and renaming a live field buys nothing. The unit of
 * {@code value} follows the kind: a percentage for verdict kinds, an anchor price for
 * {@code WATCHANCHOR}.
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

	private static final String ISIN = "isin";

	/** The model says kind; the stored field predates it and renaming a live field buys nothing. */
	private static final String ACTION = "action";

	private static final String VALUE = "value";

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
		Map<AlertKey, BigDecimal> restored = new LinkedHashMap<>();
		Object readings = stored.get(READINGS);
		if (readings instanceof List<?> entries) {
			for (Object entry : entries) {
				Document reading = (Document) entry;
				// Strictly Decimal128 — a wrong-typed value fails the load, and AlertJournal
				// refuses the cycle rather than reading a number that is not the number.
				restored.put(key(reading), reading.get(VALUE, Decimal128.class).bigDecimalValue());
			}
		}
		return AlertState.of(restored);
	}

	@Override
	public void save(AlertState state) {
		List<Document> readings = new ArrayList<>();
		state.readings().forEach((key, value) -> readings.add(document(key, value)));
		this.mongo.upsert(
				Query.query(Criteria.where("_id").is(DOCUMENT_ID)),
				new Update().set(READINGS, readings),
				COLLECTION);
	}

	private static Document document(AlertKey key, BigDecimal value) {
		return new Document()
				.append(ISIN, key.isin())
				.append(ACTION, key.kind().name())
				.append(VALUE, new Decimal128(round(value)));
	}

	/**
	 * Six decimal places: readable in the shell instead of a 34-digit expansion, yet five orders
	 * of magnitude below the smallest re-alert gate — the arithmetic never notices.
	 */
	private static BigDecimal round(BigDecimal value) {
		return value.scale() > 6 ? value.setScale(6, RoundingMode.HALF_EVEN) : value;
	}

	private static AlertKey key(Document reading) {
		return new AlertKey(reading.getString(ISIN),
				AlertKey.Kind.valueOf(reading.getString(ACTION)));
	}
}
