package capital.scalable.agent.migration;

import capital.scalable.agent.config.SettingsStore;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/** Removes the price bar's on/off switch: the day's prices are always kept. */
@ChangeUnit(id = "retirePriceCaptureSwitch-043", order = "043", author = "system")
public class M043RetirePriceCaptureSwitch {

	static final String RETIRED = "agent.prices.enabled";

	private final MongoTemplate mongo;

	public M043RetirePriceCaptureSwitch(MongoTemplate mongo) {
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
