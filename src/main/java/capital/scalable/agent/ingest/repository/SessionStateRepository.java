package capital.scalable.agent.ingest.repository;

import org.springframework.data.mongodb.repository.MongoRepository;

import capital.scalable.agent.ingest.entity.SessionStateEntity;

/** The {@code session_state} collection, one document. */
public interface SessionStateRepository extends MongoRepository<SessionStateEntity, String> {
}
