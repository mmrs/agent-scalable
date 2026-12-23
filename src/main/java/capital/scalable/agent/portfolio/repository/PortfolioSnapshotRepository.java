package capital.scalable.agent.portfolio.repository;

import capital.scalable.agent.portfolio.entity.PortfolioSnapshotEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/** The {@code portfolio_snapshot} collection, one document. */
public interface PortfolioSnapshotRepository extends MongoRepository<PortfolioSnapshotEntity, String> {
}
