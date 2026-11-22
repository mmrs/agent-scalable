package capital.scalable.agent.migration;

import java.time.Clock;
import java.util.List;
import java.util.Objects;

import org.bson.Document;

import capital.scalable.agent.config.SettingsStore;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

/**
 * Retires the desktop banner's own switch: a channel is off when its kinds are empty, as Telegram
 * and the browser already are. A switch that was off empties the desktop kinds first, so no banner
 * appears that did not before.
 */
@ChangeUnit(id = "desktopOffByItsKinds-035", order = "035", author = "system")
public class M035DesktopOffByItsKinds {

	static final String SWITCH = "agent.notifications.enabled";

	static final String KINDS = "agent.alerts.desktop-kinds";

	private final MongoTemplate mongo;

	private final Clock clock;

	public M035DesktopOffByItsKinds(MongoTemplate mongo, Clock clock) {
		this.mongo = mongo;
		this.clock = clock;
	}

	@Execution
	public void apply() {
		Document stored = this.mongo.findById(SWITCH, Document.class, SettingsStore.COLLECTION);
		if (Objects.nonNull(stored) && Boolean.FALSE.equals(stored.get("value"))) {
			this.mongo.updateFirst(new Query(Criteria.where("_id").is(KINDS)),
					new Update().set("value", List.of()).set("changedAt", this.clock.instant())
							.set("changedBy", "migration"),
					SettingsStore.COLLECTION);
		}
		this.mongo.remove(new Query(Criteria.where("_id").is(SWITCH)), SettingsStore.COLLECTION);
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar re-seeds the switch off, and the emptied kinds keep it quiet either way.
	}
}
