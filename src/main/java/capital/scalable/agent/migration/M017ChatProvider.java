package capital.scalable.agent.migration;

import com.mongodb.client.result.DeleteResult;
import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.chat.entity.ChatConversationEntity;
import capital.scalable.agent.chat.entity.ChatProviderEntity;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/**
 * Creates {@code chat_provider} and drops the conversations that predate provenance.
 *
 * <p>The new collection starts empty: no chat has chosen, so the default answers, which is what
 * every chat had before.
 *
 * <p>A conversation stored before the {@code provider} field existed names no provider, and an
 * unattributed pointer is never resumed — it might be presented to a CLI that did not issue it.
 * Removed here rather than left to be skipped on every read until its window closes.
 */
@Slf4j
@ChangeUnit(id = "chatProvider-017", order = "017", author = "system")
public class M017ChatProvider {

	private final MongoTemplate mongo;

	public M017ChatProvider(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		if (!this.mongo.collectionExists(ChatProviderEntity.COLLECTION)) {
			this.mongo.createCollection(ChatProviderEntity.COLLECTION);
		}
		DeleteResult gone = this.mongo.remove(
				Query.query(Criteria.where("provider").exists(false)),
				ChatConversationEntity.COLLECTION);
		log.info("Chat provider collection ready; {} unattributed conversation(s) dropped.",
				gone.getDeletedCount());
	}

	@RollbackExecution
	public void rollback() {
		// Nothing. The dropped pointers were unresumable either way, and an empty choice
		// collection changes nothing.
	}
}
