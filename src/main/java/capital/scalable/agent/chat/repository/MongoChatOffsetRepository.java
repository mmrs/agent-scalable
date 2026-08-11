package capital.scalable.agent.chat.repository;

import java.time.Instant;
import java.util.Date;
import java.util.Optional;

import org.bson.Document;

import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

/**
 * The Telegram offset, in MongoDB.
 *
 * <p>One document, and no TTL index — the same rule that protects the cycle clock protects this.
 * Expiring it would not reclaim meaningful space and would make the next poll replay the backlog,
 * which is the exact failure the offset exists to prevent.
 */
public class MongoChatOffsetRepository implements ChatOffsetRepository {

	static final String COLLECTION = "chat_offset";

	private static final String DOCUMENT_ID = "telegram";

	private static final String OFFSET = "offset";

	private static final String SAVED_AT = "savedAt";

	private final MongoOperations mongo;

	public MongoChatOffsetRepository(MongoOperations mongo) {
		this.mongo = mongo;
	}

	@Override
	public Optional<Long> read() {
		Document stored = this.mongo.findById(DOCUMENT_ID, Document.class, COLLECTION);
		if (stored == null) {
			return Optional.of(0L);   // never stored: a fresh install, not a lost position
		}
		Number offset = stored.get(OFFSET, Number.class);
		if (offset == null || offset.longValue() < 0) {
			return Optional.empty();
		}
		return Optional.of(offset.longValue());
	}

	@Override
	public void write(long offset) {
		this.mongo.upsert(
				Query.query(Criteria.where("_id").is(DOCUMENT_ID)),
				new Update().set(OFFSET, offset).set(SAVED_AT, Date.from(Instant.now())),
				COLLECTION);
	}
}
