package capital.scalable.agent.broker.repository;

import java.time.LocalDateTime;
import java.util.List;

import org.bson.types.Decimal128;

import capital.scalable.agent.broker.entity.CachedTradeEntity;

import org.springframework.data.domain.Limit;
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

	/** The reconciliation window as currently cached, for carrying enrichment across a replace. */
	List<CachedTradeEntity> findByExecutedAtGreaterThanEqual(LocalDateTime from);

	/**
	 * Every enriched sale's withheld tax, for the join the P&amp;L report makes.
	 *
	 * <p>A projection: the join needs an id and one decimal, and the whole-document read it
	 * replaces pulled the question, the answer and every tax component of several hundred sales
	 * across the wire to build a two-column map.
	 */
	List<TaxOnly> findByKindAndEnrichedAtIsNotNull(String kind);

	/** The two fields that join reads. */
	interface TaxOnly {

		String getId();

		Decimal128 getTaxTotal();
	}

	/** The backfill's work list: terminal sales the detail fetch has not visited yet. */
	List<CachedTradeEntity> findByKindAndStatusInAndEnrichedAtIsNullOrderByExecutedAtAscIdAsc(
			String kind, List<String> statuses, Limit limit);
}
