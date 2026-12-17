package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Drops {@code chat_provider} and {@code chat_conversation}, which {@code M044} folded into
 * {@code chat_state}.
 *
 * <p>After this an older jar finds neither: the choice falls back to the default provider and the
 * next question starts a fresh conversation.
 */
@ChangeUnit(id = "dropLegacyChatStores-045", order = "045", author = "system")
public class M045DropLegacyChatStores {

	private final MongoTemplate mongo;

	public M045DropLegacyChatStores(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		this.mongo.dropCollection(M044MergeChatState.PROVIDERS);
		this.mongo.dropCollection(M044MergeChatState.CONVERSATIONS);
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: chat_state holds the data.
	}
}
