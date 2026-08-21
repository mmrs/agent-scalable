package capital.scalable.agent.broker.repository;

import capital.scalable.agent.broker.entity.ReconciliationStampEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code trade_reconciliation} marker, as Spring Data exposes it.
 *
 * <p>Reached through {@link TradeHistoryRepository} like the trade documents themselves — the
 * stamp has no meaning apart from the cache it dates.
 */
public interface ReconciliationStampDocumentRepository
		extends MongoRepository<ReconciliationStampEntity, String> {
}
