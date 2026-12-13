package capital.scalable.agent.migration;

import capital.scalable.agent.config.SettingsStore;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/** Removes the account value's on/off switch: the day's total is always kept. */
@ChangeUnit(id = "retireAccountValueSwitch-041", order = "041", author = "system")
public class M041RetireAccountValueSwitch {

	static final String RETIRED = "agent.account-value.enabled";

	private final MongoTemplate mongo;

	public M041RetireAccountValueSwitch(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		this.mongo.remove(new Query(Criteria.where("_id").is(RETIRED)), SettingsStore.COLLECTION);
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar seeds it back.
	}
}
