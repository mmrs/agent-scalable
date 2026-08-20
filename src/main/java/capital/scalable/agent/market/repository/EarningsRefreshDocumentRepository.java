package capital.scalable.agent.market.repository;

import capital.scalable.agent.market.entity.EarningsRefreshEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code earnings_refresh} collection — one document, holding when the last full sweep
 * finished.
 */
public interface EarningsRefreshDocumentRepository
		extends MongoRepository<EarningsRefreshEntity, String> {
}
