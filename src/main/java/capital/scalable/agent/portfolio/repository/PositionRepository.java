package capital.scalable.agent.portfolio.repository;

import capital.scalable.agent.portfolio.entity.PositionEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/** The {@code held_positions} collection. */
public interface PositionRepository extends MongoRepository<PositionEntity, String> {
}
