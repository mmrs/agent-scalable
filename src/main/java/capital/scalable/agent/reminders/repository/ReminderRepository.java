package capital.scalable.agent.reminders.repository;

import java.util.List;
import java.util.Optional;

import capital.scalable.agent.reminders.entity.ReminderEntity;

/**
 * Reading and writing reminders.
 *
 * <p>A port rather than {@link ReminderDocumentRepository} itself: {@code MongoRepository} is a
 * twenty-method interface no hand-written double can implement, and the cases worth pinning here
 * are an unreadable store and a row that moved underneath a read.
 */
public interface ReminderRepository {

	ReminderEntity save(ReminderEntity reminder);

	Optional<ReminderEntity> find(String id);

	/** Everything still capable of speaking — what an evaluation asks for. */
	List<ReminderEntity> pending();

	/** Every reminder for one instrument, whatever its state, so a spent one is still findable. */
	List<ReminderEntity> forInstrument(String isin);

	List<ReminderEntity> all();
}
