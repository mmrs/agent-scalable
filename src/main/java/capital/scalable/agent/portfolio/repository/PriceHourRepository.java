package capital.scalable.agent.portfolio.repository;

import capital.scalable.agent.portfolio.entity.PriceHourEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/** The last prices of each hour, kept for weeks. */
public interface PriceHourRepository extends MongoRepository<PriceHourEntity, String> {
}
