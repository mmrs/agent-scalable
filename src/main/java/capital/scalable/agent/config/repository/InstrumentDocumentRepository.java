package capital.scalable.agent.config.repository;

import capital.scalable.agent.config.entity.InstrumentEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code instruments} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link InstrumentRepository} rather than injected directly: this bean exists only
 * when a database does, and the agent must start and answer without one.
 */
public interface InstrumentDocumentRepository extends MongoRepository<InstrumentEntity, String> {
}
