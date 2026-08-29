package capital.scalable.agent.market.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The locally held earnings calendar, and the record of when it was last swept.
 *
 * <p>Every question the agent answers about earnings is answered from here. Nothing on this
 * interface reaches the provider, which is the point: a caller waits on a database read, never on
 * a rate-limited scan of ninety symbols.
 *
 * <p>Retention has no method. It is a TTL index on the reporting date, so an entry leaving the
 * window is Mongo's work rather than a step a sweep could forget to run.
 */
public interface EarningsCalendarRepository {

	/**
	 * One stored reporting date.
	 *
	 * @param epsActual null until published — which happens after the date, never with it, so a
	 *     passed entry with no actual is a real state and not a gap to be filled
	 */
	record Entry(String symbol, String isin, String name, LocalDate date, BigDecimal epsEstimate,
			BigDecimal epsActual, Instant fetchedAt) {

		/**
		 * Whether results are actually out.
		 *
		 * <p>Taken from the presence of an actual figure, never from the date having passed: a
		 * date says a report is <em>scheduled</em>, and only a figure says it happened.
		 */
		public boolean reported() {
			return Objects.nonNull(this.epsActual);
		}
	}

	/**
	 * When the calendar was last swept in full, how completely, and how far ahead it could see.
	 *
	 * @param coveredTo the furthest reporting date the sweep received, or null when it received
	 *     none — the honest forward edge, since the configured horizon is only what was asked for
	 * @param neverReport followed instruments left out because they do not report at all, so
	 *     excluded-by-design stays distinguishable from refused and from covered-but-quiet
	 */
	record Refresh(Instant completedAt, int symbolsSwept, int symbolsFailed,
			List<String> failedSymbols, List<String> sweptSymbols, LocalDate coveredTo,
			List<String> neverReport) {
	}

	/** Writes each entry, replacing any stored under the same symbol and date. */
	void upsert(Collection<Entry> entries);

	/** Everything dated within the range, both ends inclusive. */
	List<Entry> inRange(LocalDate from, LocalDate to);

	/**
	 * The most recent entry for one instrument dated on or before a day — when it last reported.
	 *
	 * <p>Keyed by ISIN rather than symbol. A market-data symbol is corrected from time to time —
	 * five were on 19.08.2026 — and keying history on it would leave every date accumulated under
	 * the old symbol unreachable while the rows sat in the collection.
	 *
	 * <p>Ordered by the reporting date rather than by when the row was written: the newest row is
	 * not the latest report, and answering with the wrong one would name a date that has already
	 * been superseded.
	 */
	Optional<Entry> latestOnOrBefore(String isin, LocalDate day);

	/**
	 * The soonest report on or after a day — what "the next one" resolves to.
	 *
	 * <p>Empty is "cannot say yet", never "never": a sweep withdraws projections as they shift, and
	 * an unfollowed name stops being swept at all.
	 */
	Optional<Entry> earliestAfter(String isin, LocalDate day);

	/** The instrument a stored symbol belongs to, so a caller's ticker resolves to its history. */
	Optional<String> isinForSymbol(String symbol);

	/**
	 * The oldest date held at all, or empty when nothing is stored.
	 *
	 * <p>What lets an answer say how far the record reaches, so a bounded record reads as bounded
	 * rather than as a name that never reported.
	 */
	Optional<LocalDate> earliestDateHeld();

	/** Distinct symbols with an entry dated in the range — what the near refresh re-asks about. */
	List<String> symbolsDatedIn(LocalDate from, LocalDate to);

	/**
	 * Drops one symbol's unconfirmed entries dated on or after a day, except the dates given.
	 *
	 * <p>How a rescheduled or cancelled report stops existing. From the day <em>inclusive</em>: a
	 * date the provider has moved away from is withdrawn even once it has arrived, or it would sit
	 * in the record for ever as a day the name reported on when nothing happened.
	 *
	 * <p>Never touches an entry carrying an actual EPS. A published figure is a report that
	 * demonstrably happened, so no later silence from the provider may retract it.
	 */
	void removeUnconfirmedFrom(String symbol, LocalDate from, Collection<LocalDate> keep);

	/**
	 * Drops unconfirmed entries dated after a day for every symbol outside the given set.
	 *
	 * <p>An instrument that leaves the followed set stops being swept, so nothing would ever
	 * revisit its forward dates and they would be answered for years. Its past stays: that is
	 * history, and it remains true whether or not the name is still held.
	 */
	void removeUnfollowedFutures(LocalDate after, Collection<String> followed);

	/** Empty until a full sweep has completed — the state that must read as cold, not as empty. */
	Optional<Refresh> readRefresh();

	void writeRefresh(Refresh refresh);
}
