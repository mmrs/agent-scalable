package capital.scalable.agent.migration;

import java.util.Objects;

import org.bson.Document;

import capital.scalable.agent.chat.entity.ChatStateEntity;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

/**
 * Folds {@code chat_provider} and {@code chat_conversation} into {@code chat_state}, one document
 * per chat.
 *
 * <p>The old collections are dropped by {@code M045}, not here. Copying sets
 * fields rather than replacing the document, so a re-run cannot erase a choice made since.
 */
@ChangeUnit(id = "mergeChatState-044", order = "044", author = "system")
public class M044MergeChatState {

	static final String PROVIDERS = "chat_provider";

	static final String CONVERSATIONS = "chat_conversation";

	private final MongoTemplate mongo;

	public M044MergeChatState(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		for (Document choice : this.mongo.getCollection(PROVIDERS).find()) {
			this.mongo.upsert(byId(choice.get("_id")),
					new Update().set("provider", choice.get("provider")), ChatStateEntity.COLLECTION);
		}
		for (Document stored : this.mongo.getCollection(CONVERSATIONS).find()) {
			if (Objects.isNull(stored.get("provider"))) {
				continue; // unattributed: never resumable, as M017 already ruled
			}
			this.mongo.upsert(byId(stored.get("_id")), new Update()
					.set("resumeId", stored.get("resumeId"))
					.set("completedAt", stored.get("completedAt"))
					.set("redacted", stored.get("redacted"))
					.set("resumeProvider", stored.get("provider")), ChatStateEntity.COLLECTION);
		}
	}

	private static Query byId(Object id) {
		return Query.query(Criteria.where("_id").is(id));
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: the old collections were never touched.
	}
}
