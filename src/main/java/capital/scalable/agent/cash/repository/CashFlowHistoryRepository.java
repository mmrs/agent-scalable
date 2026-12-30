package capital.scalable.agent.cash.repository;

import java.util.function.Predicate;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import capital.scalable.agent.cash.model.ObservedCashFlow;

/**
 * The account's cash movements, so a period can state what was paid in and taken out.
 *
 * <p>A port rather than the document repository itself, for the reason
 * {@code TradeHistoryRepository} gives: the readers stay testable without one.
 *
 * <p>No reconciliation stamp and no window of its own. Cash rides the trade sync's tick, so the
 * stamp that decides whether a deep pass is owed is the one already there.
 */
public interface CashFlowHistoryRepository {

	/** True when nothing is cached — what the backfill exists to fix. */
	boolean isEmpty();

	/** Every cached movement, oldest first. */
	List<ObservedCashFlow> all();

	/** Every cached fee, oldest first. Kept apart: no other read here returns one. */
	List<ObservedCashFlow> fees();

	/** The movements between these instants, oldest first. Both bounds inclusive. */
	List<ObservedCashFlow> between(LocalDateTime from, LocalDateTime to);

	/**
	 * When the earliest cached movement happened, or empty when nothing is cached.
	 *
	 * <p>What a period report needs to say whether it covers the whole span asked for: a total over
	 * a history that starts after the question does is not the answer to the question.
	 */
	Optional<LocalDateTime> earliest();

	/**
	 * Stores these movements and fees.
	 *
	 * <p>Keyed by the broker's transaction id, so re-writing one replaces it rather than adding a
	 * second — and a duplicated deposit inflates the one figure this store exists to state.
	 */
	void cache(List<ObservedCashFlow> movements, Instant at);

	/**
	 * Replaces the movements and fees from {@code from} onwards with exactly these.
	 *
	 * <p>What {@link #cache} alone cannot do: it only ever upserts, so a deposit the broker later
	 * cancels or reverses is never observed again and stays in the store forever, inflating every
	 * total that includes its period.
	 *
	 * <p>Refuses a replace that would delete most of what it holds, the way the trade and income
	 * paths do: a truncated fetch looks exactly like a window retracting wholesale.
	 *
	 * @param gone whether a record the window no longer lists may be deleted; one the broker still
	 *     has may not, since no later pass is sure to fetch it again
	 */
	void replaceWindow(LocalDateTime from, List<ObservedCashFlow> movements, Instant at,
			Predicate<String> gone);
}
