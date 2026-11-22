package capital.scalable.agent.broker.repository;

import java.util.Optional;

import capital.scalable.agent.broker.entity.SessionSightingEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code session_sightings} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link SessionSightingRepository}: the reminder reads a sighting, not a
 * document.
 */
public interface SessionSightingDocumentRepository
		extends MongoRepository<SessionSightingEntity, String> {

	Optional<SessionSightingEntity> findFirstByOrderByFirstSeenAtDesc();
}
