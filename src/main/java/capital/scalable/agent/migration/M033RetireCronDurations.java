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
 * Removes the durations that repeated a cron beside them: the monitor's interval and the
 * reminder, earnings and calendar ticks. The code reads the gap from the cron, or not at all.
 *
 * <p>The seed no longer ships them, so a stored copy would only be skipped with a warning at
 * every start. An older jar seeds them back with their defaults.
 */
@ChangeUnit(id = "retireCronDurations-033", order = "033", author = "system")
public class M033RetireCronDurations {

	static final List<String> RETIRED = List.of("agent.monitor.interval", "agent.reminders.tick",
			"agent.earnings.tick", "agent.earnings.calendar.tick");

	private final MongoTemplate mongo;

	public M033RetireCronDurations(MongoTemplate mongo) {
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
