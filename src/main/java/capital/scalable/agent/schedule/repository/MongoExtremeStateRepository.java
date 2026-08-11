package capital.scalable.agent.schedule.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import org.bson.Document;

import capital.scalable.agent.engine.service.ExtremeTracker;

import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/**
 * Extremes in MongoDB, one document per instrument.
 *
 * <p>Figures are stored as strings: a {@code BigDecimal} round-tripped through a double is how a
 * price stops being the price. No TTL index, and none may be added — an expired high would re-fire
 * as a fresh record the day the price next moved (design D10).
 */
public class MongoExtremeStateRepository implements ExtremeStateRepository {

	static final String COLLECTION = "extreme_state";

	private final MongoOperations mongo;

	public MongoExtremeStateRepository(MongoOperations mongo) {
		this.mongo = mongo;
	}

	@Override
	public Map<String, ExtremeTracker.Extreme> load() {
		Map<String, ExtremeTracker.Extreme> out = new HashMap<>();
		for (Document stored : this.mongo.findAll(Document.class, COLLECTION)) {
			out.put(stored.getString("_id"), new ExtremeTracker.Extreme(
					decimal(stored, "high"), instant(stored, "whenHigh"),
					decimal(stored, "low"), instant(stored, "whenLow")));
		}
		return out;
	}

	@Override
	public void save(Map<String, ExtremeTracker.Extreme> extremes) {
		extremes.forEach((isin, extreme) -> {
			Document document = new Document("_id", isin);
			put(document, "high", extreme.high(), extreme.whenHigh());
			put(document, "low", extreme.low(), extreme.whenLow());
			this.mongo.getCollection(COLLECTION).replaceOne(
					new Document("_id", isin), document,
					new com.mongodb.client.model.ReplaceOptions().upsert(true));
		});
		// Forgetting is part of saving: a pruned instrument left behind would resurrect on the
		// next load with an extreme nothing maintains.
		this.mongo.remove(Query.query(Criteria.where("_id").nin(extremes.keySet())), COLLECTION);
	}

	private static void put(Document document, String name, BigDecimal value,
			Instant when) {
		if (value != null) {
			document.append(name, value.toPlainString());
		}
		if (when != null) {
			document.append("when" + Character.toUpperCase(name.charAt(0)) + name.substring(1),
					Date.from(when));
		}
	}

	private static BigDecimal decimal(Document stored, String name) {
		String value = stored.getString(name);
		return value == null ? null : new BigDecimal(value);
	}

	private static Instant instant(Document stored, String name) {
		Date value = stored.getDate(name);
		return value == null ? null : value.toInstant();
	}
}
