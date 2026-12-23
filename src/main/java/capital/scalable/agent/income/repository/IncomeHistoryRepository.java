package capital.scalable.agent.income.repository;

import java.util.function.Predicate;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import capital.scalable.agent.income.model.ObservedIncome;

/**
 * The account's income records, so the P&amp;L can state what was received and what was withheld.
 *
 * <p>A port rather than the document repository itself, for the reason {@code TradeHistoryRepository}
 * gives: the readers stay testable without one, and {@code MongoRepository} is a twenty-method
 * interface no hand-written double can implement.
 *
 * <p>No reconciliation stamp of its own. Income rides the trade sync's tick, so the stamp that
 * decides whether a deep pass is owed is the one already there — two stamps would be two syncs.
 */
public interface IncomeHistoryRepository {

	/** True when nothing is cached — what the backfill exists to fix. */
	boolean isEmpty();

	/** Every cached record, oldest first, with whatever enrichment it carries. */
	List<StoredIncome> all();

	/**
	 * How many records the cache holds from {@code from} onwards.
	 *
	 * <p>The window, not the collection: whether a replace may proceed turns on what is cached
	 * inside the slice being replaced, and income old enough to sit outside it says nothing about
	 * whether the broker's answer for that slice is trustworthy.
	 */
	long countFrom(LocalDateTime from);

	/**
	 * Stores these records.
	 *
	 * <p>Keyed by the broker's transaction id, so re-writing one replaces it rather than adding a
	 * second — and a duplicated distribution inflates a withheld total that exists to be
	 * reconciled against the broker's own display.
	 */
	void cache(List<ObservedIncome> income, Instant at);

	/**
	 * Replaces the slice from {@code from} on with exactly these records.
	 *
	 * <p>Replace, not merge: a record no longer in the broker's window has been retracted, and an
	 * upsert would keep it for ever. Enrichment is carried across by transaction id, and
	 * everything before {@code from} is untouched.
	 *
	 * @param gone whether a record the window no longer lists may be deleted; one the broker still
	 *     has may not, since no later pass is sure to fetch it again
	 */
	void replaceWindow(LocalDateTime from, List<ObservedIncome> income, Instant at,
			Predicate<String> gone);

	/**
	 * Records a detail fetch could still add figures to, oldest first, at most {@code limit}.
	 *
	 * <p>Kinds the broker does not itemise — the standalone tax bookings — are never in this list:
	 * they carry no {@code tax_details}, so asking spends a call to learn nothing.
	 */
	List<String> unenriched(int limit);

	/**
	 * Attaches the detail record's figures to one cached record. A figure the broker reported
	 * empty stays null — absent is a different claim than zero. Unknown ids are ignored: the
	 * record may have been reconciled away since.
	 */
	void enrich(String id, Figures figures);

	/** One cached record: what the broker reported, plus what the detail record added. */
	record StoredIncome(ObservedIncome observed, BigDecimal grossAmount, BigDecimal taxAmount,
			Instant enrichedAt) {

		/** Whether a detail record has been read for this one — never inferred from the figures. */
		public boolean enriched() {
			return Objects.nonNull(this.enrichedAt);
		}
	}

	/** What one detail record stated, with when it was asked. */
	record Figures(BigDecimal grossAmount, BigDecimal taxAmount, Instant at) {
	}
}
