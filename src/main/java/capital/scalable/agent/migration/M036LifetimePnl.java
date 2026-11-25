package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Created {@code lifetime_pnl}, which the projection wrote for a day before M037's
 * {@code account_value_history} replaced it. Kept so a fresh database matches one that ran it.
 */
@ChangeUnit(id = "lifetimePnl-036", order = "036", author = "system")
public class M036LifetimePnl {

	private static final String COLLECTION = "lifetime_pnl";

	private final MongoTemplate mongo;

	public M036LifetimePnl(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		if (!this.mongo.collectionExists(COLLECTION)) {
			this.mongo.createCollection(COLLECTION);
		}
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an empty collection changes nothing for a jar that does not read it.
	}
}
