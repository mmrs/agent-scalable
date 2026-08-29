package capital.scalable.agent.reminders.repository;

import java.util.List;

import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.ReminderState;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code reminders} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link ReminderRepository} rather than injected directly, for the reason
 * {@code InstrumentDocumentRepository} gives: the port is what a test can double.
 */
public interface ReminderDocumentRepository extends MongoRepository<ReminderEntity, String> {

	List<ReminderEntity> findByState(ReminderState state);

	List<ReminderEntity> findByIsin(String isin);
}
