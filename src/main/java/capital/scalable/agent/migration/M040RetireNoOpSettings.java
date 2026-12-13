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
 * Removes the settings a console edit saved and nothing read: the three TTL windows, each built
 * into its index once by a migration, and the macOS-only banner options the Linux host never
 * uses. They are protected yaml now, which already wins over any stored copy before this runs.
 */
@ChangeUnit(id = "retireNoOpSettings-040", order = "040", author = "system")
public class M040RetireNoOpSettings {

	static final List<String> RETIRED = List.of("agent.usage.retention",
			"agent.reports.journal-retention", "agent.earnings.calendar.retention",
			"agent.notifications.prefer-terminal-notifier", "agent.notifications.sender",
			"agent.notifications.sound");

	private final MongoTemplate mongo;

	public M040RetireNoOpSettings(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		this.mongo.remove(new Query(Criteria.where("_id").in(RETIRED)), SettingsStore.COLLECTION);
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar seeds its own copies back.
	}
}
