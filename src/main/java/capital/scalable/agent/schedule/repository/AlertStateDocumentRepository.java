package capital.scalable.agent.schedule.repository;

import capital.scalable.agent.schedule.entity.AlertStateEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code alert_state} collection, as Spring Data exposes it.
 */
public interface AlertStateDocumentRepository extends MongoRepository<AlertStateEntity, String> {
}
