package capital.scalable.agent.schedule.repository;

import java.time.Instant;
import java.util.Date;
import java.util.Optional;

import org.bson.Document;

import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

/**
 * When the monitor last completed a cycle, in MongoDB.
 *
 * <p>One document. The count is incremented server-side rather than read-modify-written, so two
 * cycles that somehow overlap cannot lose one another's increment.
 *
 * <p>No TTL index, and none may be added: this timestamp is precisely what a later run compares
 * against to notice that cycles were missed while the machine slept (design D10).
 */
public class MongoCycleStateRepository implements CycleStateRepository {

	static final String COLLECTION = "cycle_state";

	private static final String DOCUMENT_ID = "current";

	private static final String LAST_COMPLETED = "lastCompleted";

	private static final String COUNT = "count";

	private final MongoOperations mongo;

	public MongoCycleStateRepository(MongoOperations mongo) {
		this.mongo = mongo;
	}

	@Override
	public Optional<Instant> lastCompleted() {
		Document stored = current();
		if (stored == null) {
			return Optional.empty();
		}
		Date when = stored.getDate(LAST_COMPLETED);
		return Optional.ofNullable(when).map(Date::toInstant);
	}

	@Override
	public long count() {
		Document stored = current();
		if (stored == null) {
			return 0L;
		}
		Number counted = stored.get(COUNT, Number.class);
		return counted == null ? 0L : counted.longValue();
	}

	@Override
	public void recordCompleted(Instant when) {
		this.mongo.upsert(
				Query.query(Criteria.where("_id").is(DOCUMENT_ID)),
				new Update().set(LAST_COMPLETED, Date.from(when)).inc(COUNT, 1L),
				COLLECTION);
	}

	private Document current() {
		return this.mongo.findById(DOCUMENT_ID, Document.class, COLLECTION);
	}
}
