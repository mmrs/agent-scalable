package capital.scalable.agent.reminders.repository;

import java.util.List;
import java.util.Optional;

import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.ReminderState;

import org.springframework.stereotype.Repository;

/**
 * Reminders in MongoDB, so one recorded from an editor session is in force for the ticker running
 * on the server.
 *
 * <p>An adapter, and a thin one: everything here is Spring Data's. Saving a whole entity rather
 * than composing an update document is deliberate — a versioned save turns a lost update into a
 * reported one, and the auditing callback fills the timestamps, both of which an update skips.
 */
@Repository
public class MongoReminderRepository implements ReminderRepository {

	private final ReminderDocumentRepository documents;

	public MongoReminderRepository(ReminderDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public ReminderEntity save(ReminderEntity reminder) {
		return this.documents.save(reminder);
	}

	@Override
	public Optional<ReminderEntity> find(String id) {
		return this.documents.findById(id);
	}

	@Override
	public List<ReminderEntity> pending() {
		return this.documents.findByState(ReminderState.PENDING);
	}

	@Override
	public List<ReminderEntity> forInstrument(String isin) {
		return this.documents.findByIsin(isin);
	}

	@Override
	public List<ReminderEntity> all() {
		return this.documents.findAll();
	}
}
