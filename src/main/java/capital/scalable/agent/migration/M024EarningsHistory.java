package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import capital.scalable.agent.market.entity.EarningsHistoryEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Creates {@code earnings_history}, empty: the first sweep after deploy asks for every symbol with
 * a reported quarter in the calendar.
 */
@ChangeUnit(id = "earningsHistory-024", order = "024", author = "system")
public class M024EarningsHistory {

	private final MongoTemplate mongo;

	public M024EarningsHistory(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		if (!this.mongo.collectionExists(EarningsHistoryEntity.COLLECTION)) {
			this.mongo.createCollection(EarningsHistoryEntity.COLLECTION);
		}
	}

	@RollbackExecution
	public void rollback() {
		// Nothing. An empty collection left behind by a rolled-back jar changes nothing.
	}
}
