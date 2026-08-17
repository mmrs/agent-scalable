package capital.scalable.agent.config.repository;

import capital.scalable.agent.config.entity.InstrumentEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code instruments} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link InstrumentRepository} rather than injected directly: the port is what a
 * test can double. MongoDB is required — there is no mode without it.
 */
public interface InstrumentDocumentRepository extends MongoRepository<InstrumentEntity, String> {
}
