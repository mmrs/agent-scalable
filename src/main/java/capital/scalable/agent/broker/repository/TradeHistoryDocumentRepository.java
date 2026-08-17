package capital.scalable.agent.broker.repository;

import java.time.LocalDateTime;
import java.util.List;

import capital.scalable.agent.broker.entity.CachedTradeEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code trade_history} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link TradeHistoryRepository} rather than injected directly: this bean exists
 * only when a database does, and the agent must start and report without one.
 */
public interface TradeHistoryDocumentRepository
		extends MongoRepository<CachedTradeEntity, String> {

	/** By the broker's own clock, then id — the order the live path sorts by, so a warm ledger
	 * sees the sequence a cold one does. */
	List<CachedTradeEntity> findByExecutedAtLessThanOrderByExecutedAtAscIdAsc(LocalDateTime cutoff);

	/** The same order, with no cutoff — everything a sync job has gathered so far. */
	List<CachedTradeEntity> findAllByOrderByExecutedAtAscIdAsc();
}
