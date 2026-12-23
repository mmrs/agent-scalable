package capital.scalable.agent.portfolio.repository;

import capital.scalable.agent.portfolio.entity.PriceTickEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/** The prices of each monitor cycle, kept for days. */
public interface PriceTickRepository extends MongoRepository<PriceTickEntity, String> {
}
