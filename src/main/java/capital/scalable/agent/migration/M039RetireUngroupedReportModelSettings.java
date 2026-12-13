package capital.scalable.agent.migration;

import java.util.List;

import capital.scalable.agent.config.SettingsStore;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/**
 * Removes the reports' provider and effort under their first names, renamed model-provider and
 * model-effort so the console lists them together. The seed inserts the new names before this
 * runs, and the old ones are already ignored as keys the seed no longer names.
 */
@ChangeUnit(id = "retireUngroupedReportModelSettings-039", order = "039", author = "system")
public class M039RetireUngroupedReportModelSettings {

	static final List<String> RETIRED = List.of("agent.scheduled-reports.provider",
			"agent.scheduled-reports.effort");

	private final MongoTemplate mongo;

	public M039RetireUngroupedReportModelSettings(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		this.mongo.remove(new Query(Criteria.where("_id").in(RETIRED)), SettingsStore.COLLECTION);
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar seeds its own names back.
	}
}
