package capital.scalable.agent.broker.repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import capital.scalable.agent.broker.model.ObservedTrade;

/**
 * Settled trade history, so the ledger stops re-reading four years of it.
 *
 * <p>A port rather than the document repository itself, for the reason
 * {@code InstrumentRepository} gives: the engine stays testable without one, and
 * {@code MongoRepository} is a twenty-method interface no hand-written double can implement.
 *
 * <p>The unit is an instant, not a day. The broker's own filter takes a timestamp, so a date-shaped
 * boundary only added a second way to say the same thing.
 */
public interface TradeHistoryRepository {

	/** True when nothing is cached, which is the one case that must page the whole history. */
	boolean isEmpty();

	/** Every cached trade executed before {@code cutoff}, in the order the ledger pairs them. */
	List<ObservedTrade> cachedBefore(LocalDateTime cutoff);

	/**
	 * Every cached trade, with no cutoff — what a report reads when a sync job, not the report
	 * itself, is what talks to the broker.
	 */
	List<ObservedTrade> all();

	/**
	 * Stores these trades.
	 *
	 * <p>Keyed by the broker's transaction id, so re-writing one replaces it rather than adding a
	 * second — and a duplicated trade is exactly what inflates a realized total with no sign that
	 * it happened.
	 */
	void cache(List<ObservedTrade> trades, Instant at);

	/** When the oldest row here was written — the age the cache is judged stale by. */
	Optional<Instant> oldestWrite();

	/** Drops everything, for a rebuild after the cache has aged out. */
	void clear();
}
