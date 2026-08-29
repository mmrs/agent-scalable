package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.reminders.entity.ReminderEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Applies {@link ReminderEntity}'s indexes to the {@code reminders} collection.
 *
 * <p>No data migration: the collection starts empty, and every row in it is something the user
 * said. There is nothing to derive one from.
 *
 * <p>No TTL, for the reason {@code instruments} gives of its own: an expiring row would silently
 * stop a reminder the user is still relying on, and silence here is indistinguishable from a
 * broken feature. An unbounded reminder ends when it is cancelled and not before.
 *
 * <p>The compound index serves the evaluation read, which asks for pending rows every tick.
 */
@ChangeUnit(id = "reminders-015", order = "015", author = "system")
public class M015Reminders extends AbstractCreateIndex<ReminderEntity> {

	public M015Reminders(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<ReminderEntity> getDocumentClass() {
		return ReminderEntity.class;
	}
}
