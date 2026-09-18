package capital.scalable.agent.broker.repository;

import java.time.LocalDateTime;
import java.util.List;

import capital.scalable.agent.broker.entity.CachedTradeEntity;
import capital.scalable.agent.broker.entity.TransactionType;

import org.springframework.data.domain.Limit;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The security rows of {@code broker_transactions}, as Spring Data exposes it.
 *
 * <p>Every method carries a {@code Type} predicate. The collection holds income and cash rows,
 * and a query without one maps a deposit into a {@link CachedTradeEntity} — or worse, for the
 * counts, answers a question about trades with a number covering everything.
 *
 * <p>Reached through {@link TradeHistoryRepository} rather than injected directly: this bean exists
 * only when a database does, and the agent must start and report without one.
 */
public interface TradeHistoryDocumentRepository
		extends MongoRepository<CachedTradeEntity, String> {

	/**
	 * The enrichment already held for these ids, type-filtered.
	 *
	 * <p>Not the inherited {@code findAllById}, which carries no type: a {@code CASH} document
	 * mapped into a {@link CachedTradeEntity} throws from its compact constructor.
	 *
	 * <p>The concrete route is the {@code "?"} id the normaliser writes when the feed carries
	 * none — a trade and a cash row without ids both land on {@code _id = "?"}.
	 */
	List<CachedTradeEntity> findByTypeAndIdIn(TransactionType type, List<String> ids);

	/** How many security rows are cached — the empty check the cold rebuild gates on. */
	long countByType(TransactionType type);

	/** By the broker's own clock, then id — the order the live path sorts by, so a warm ledger
	 * sees the sequence a cold one does. */
	List<CachedTradeEntity> findByTypeAndOccurredAtLessThanOrderByOccurredAtAscIdAsc(
			TransactionType type, LocalDateTime cutoff);

	/** The same order, with no cutoff — everything a sync job has gathered so far. */
	List<CachedTradeEntity> findByTypeOrderByOccurredAtAscIdAsc(TransactionType type);

	/** The reconciliation window as currently cached, for carrying enrichment across a replace. */
	List<CachedTradeEntity> findByTypeAndOccurredAtGreaterThanEqual(
			TransactionType type, LocalDateTime from);

	/** The backfill's work list: terminal sales the detail fetch has not visited yet. */
	List<CachedTradeEntity> findByTypeAndKindAndStatusInAndEnrichedAtIsNullOrderByOccurredAtAscIdAsc(
			TransactionType type, String kind, List<String> statuses, Limit limit);
}
