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
 * Removes settings that only repeated another: the schedule zone (always the market-hours zone)
 * and the trade-history sync interval (the gap its cron already sets).
 *
 * <p>The seed no longer ships them, so a stored copy would only be skipped with a warning at
 * every start. An older jar seeds them back with their defaults.
 */
@ChangeUnit(id = "retireDuplicateSettings-032", order = "032", author = "system")
public class M032RetireDuplicateSettings {

	static final List<String> RETIRED = List.of("agent.schedule.zone", "agent.broker.history-sync-interval");

	private final MongoTemplate mongo;

	public M032RetireDuplicateSettings(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		this.mongo.remove(new Query(Criteria.where("_id").in(RETIRED)), SettingsStore.COLLECTION);
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar re-seeds a missing key with its default.
	}
}
