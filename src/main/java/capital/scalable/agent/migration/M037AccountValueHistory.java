package capital.scalable.agent.migration;

import capital.scalable.agent.portfolio.entity.AccountValueEntity;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Creates {@code account_value_history}. {@code lifetime_pnl}, which M036 made and nothing writes
 * any more, was left in place here and dropped by M038.
 */
@ChangeUnit(id = "accountValueHistory-037", order = "037", author = "system")
public class M037AccountValueHistory {

	private final MongoTemplate mongo;

	public M037AccountValueHistory(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		if (!this.mongo.collectionExists(AccountValueEntity.COLLECTION)) {
			this.mongo.createCollection(AccountValueEntity.COLLECTION);
		}
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an empty collection changes nothing for a jar that does not read it.
	}
}
