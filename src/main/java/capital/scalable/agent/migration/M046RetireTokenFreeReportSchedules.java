package capital.scalable.agent.migration;

import java.util.regex.Pattern;

import capital.scalable.agent.config.SettingsStore;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/**
 * Removes the schedules of the reports that are now console pages, built from the stores when
 * opened: realized P&amp;L, volume, projection, cash flow, alert journal and earnings reaction.
 */
@ChangeUnit(id = "retireTokenFreeReportSchedules-046", order = "046", author = "system")
public class M046RetireTokenFreeReportSchedules {

	static final Pattern RETIRED = Pattern.compile(
			"^agent\\.scheduled-reports\\.(pnl|volume|projection|cash-flow|alerts|earnings-reaction)\\..*");

	private final MongoTemplate mongo;

	public M046RetireTokenFreeReportSchedules(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		this.mongo.remove(new Query(Criteria.where("_id").regex(RETIRED)), SettingsStore.COLLECTION);
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar seeds them back.
	}
}
