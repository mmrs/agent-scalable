package capital.scalable.agent.migration;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Date;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;

import org.bson.Document;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

/**
 * Rewrites {@code reminders.offsetTime} from a date to the time of day it always meant.
 *
 * <p>A time of day is not an instant. Written before the converter existed, the driver's default
 * put 09:00 in as {@code 2026-08-27T07:00:00Z} — the creation day as noise, and the machine's zone
 * baked into the value.
 *
 * <p>It read back correctly only while the process kept the zone that wrote it. Move the box and a
 * reminder set for 09:00 fires at 07:00, with nothing to show for it.
 */
@Slf4j
@ChangeUnit(id = "reminderOffsetTime-016", order = "016", author = "system")
public class M016ReminderOffsetTime {

	private final MongoTemplate mongo;

	private final ZoneId localZone;

	public M016ReminderOffsetTime(MongoTemplate mongo, ZoneId localZone) {
		this.mongo = mongo;
		this.localZone = localZone;
	}

	/**
	 * Recovered through the civil zone, which is what these times were always expressed in — and
	 * on the machine that wrote them, the same zone the driver's default happened to use.
	 *
	 * <p>{@code ofInstant} applies the offset in force at that instant, so a row written in August
	 * is still recovered as 09:00 when this runs in January.
	 */
	@Execution
	public void toTimeOfDay() {
		int rewritten = 0;
		for (Document row : this.mongo.getCollection("reminders")
				.find(new Document("offsetTime", new Document("$type", "date")))) {
			Date stored = row.getDate("offsetTime");
			LocalTime meant = LocalTime.ofInstant(stored.toInstant(), this.localZone);
			this.mongo.updateFirst(Query.query(Criteria.where("_id").is(row.get("_id"))),
					new Update().set("offsetTime", meant.toString()), "reminders");
			rewritten++;
		}
		log.info("Reminder offsetTime rewritten as a time of day: {} row(s).", rewritten);
	}

	@RollbackExecution
	public void rollback() {
		// Nothing. The text form is what the field always meant; going back would restore a value
		// whose correctness depended on the process zone.
	}
}
