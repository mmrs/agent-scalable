package capital.scalable.agent.portfolio.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import capital.scalable.agent.portfolio.model.PriceAnomaly;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.model.PriceExtremes;

/**
 * The stored daily price bars, as the agent reads and writes them.
 *
 * <p>A port rather than a Spring Data interface used directly, matching {@code
 * TradeHistoryRepository}: it keeps the wire types and the upsert operators in one adapter, and
 * leaves callers talking about bars and dates.
 */
public interface PriceHistoryRepository {

	/**
	 * One instrument's observation on its way into the day's bar, with its gap already judged.
	 *
	 * @param anomaly null when the gap from the previous close was unremarkable or unmeasurable,
	 *     which is almost always
	 */
	record Observation(String isin, BigDecimal price, String currency, PriceAnomaly anomaly,
			BigDecimal ratio) {

		public Observation(String isin, BigDecimal price, String currency) {
			this(isin, price, currency, null, null);
		}
	}

	/**
	 * Folds one cycle's observations into the day's bars, in a single write.
	 *
	 * <p>Per instrument: the open is set only if the day has no row yet, the high never decreases,
	 * the low never increases, and the close is overwritten every time.
	 *
	 * <p>That is what makes the last observation of a session the close without anyone having to
	 * know which one is last, and what makes a repeated or out-of-order cycle harmless.
	 */
	void capture(List<Observation> observations, LocalDate date, Instant at);

	/**
	 * Every stored bar for these instruments across a closed range, keyed by ISIN and ordered by
	 * date.
	 *
	 * <p>The read a report makes. One query answers every window, the split scan, today's bar and
	 * the trailing extremes for the whole portfolio — where asking per instrument per window cost
	 * over a thousand sequential round trips to a remote replica set.
	 *
	 * <p>Each list is ascending by date — part of the contract, not an accident of the current
	 * implementation: the window service's baseline lookup takes the LAST element at or before a
	 * target, which is only the newest one because of this ordering.
	 */
	Map<String, List<PriceBar>> between(List<String> isins, LocalDate from, LocalDate to);

	/**
	 * Seeds days the store does not already hold, and never touches one it does.
	 *
	 * <p>Insert-only by construction — every field is written with {@code $setOnInsert} — so a day
	 * the monitor actually watched can never be overwritten by a fetched one, and re-running is a
	 * no-op rather than a rewrite.
	 *
	 * <p>Close only. The broker's chart series carries no high or low at any timeframe, and
	 * filling those with the close would state a range nobody measured.
	 *
	 * @return how many days were newly written
	 */
	int seed(String isin, Map<LocalDate, BigDecimal> closes, String currency, Instant at,
			String timeframe);

	/**
	 * How much of a window each instrument holds, and what the broker said its floor was.
	 *
	 * <p>One aggregation for the whole set. Counting rows rather than comparing one date: a single
	 * oldest row says nothing about the holes behind it, and an instrument with 51 of 127 days read
	 * as covered under the date rule.
	 *
	 * @param earliest the oldest day held, whatever the window asked about — the stamp's
	 *     companion, since a floor is only a floor relative to what was asked for
	 * @param seededFrom the timeframe stamped on the oldest row, or null when no seed wrote it
	 * @param askedAt when that request was made, or null when it was not kept
	 */
	record Coverage(int rows, LocalDate earliest, String seededFrom, Instant askedAt) {
	}

	Map<String, Coverage> coverage(List<String> isins, LocalDate from);

	/**
	 * Records that a request of this width was made, and when.
	 *
	 * <p>Stamps the oldest row stored, whichever row the answer reached: that is the one
	 * {@link #coverage} reads. An empty answer is still an answer, and unrecorded it is asked again
	 * on every tick.
	 *
	 * @return whether a row existed to carry the stamp. False for an instrument with no rows at
	 *     all — nothing has been observed or seeded for it yet, so there is nothing to mark and it
	 *     is asked again until capture writes its first day.
	 */
	boolean markAsked(String isin, String timeframe, Instant at);

	/** The bar for exactly this day, if one was written. */
	Optional<PriceBar> on(String isin, LocalDate date);

	/** Every instrument's bar for exactly this day, keyed by ISIN — the classification's input. */
	Map<String, PriceBar> on(List<String> isins, LocalDate date);

	/**
	 * The most recent bar strictly before this date — what a day change measures against, so a
	 * weekend or an outage resolves to the last day actually recorded rather than to nothing.
	 */
	Optional<PriceBar> latestBefore(String isin, LocalDate exclusiveEnd);

	/**
	 * The most recent bar at or before a target date — a window's baseline.
	 *
	 * <p>Empty means the store holds nothing that old, which is the honest answer for a window
	 * reaching further back than capture has been running.
	 */
	Optional<PriceBar> latestOnOrBefore(String isin, LocalDate target);

	/** The first day ever recorded for an instrument, so unavailability can say since when. */
	Optional<LocalDate> earliestDate(String isin);

	/**
	 * The first day recorded for each of these instruments, in one query.
	 *
	 * <p>Asked in bulk because the caller asks about every followed name at once: eighty-six
	 * sequential lookups against a remote replica set is half a minute, and the tick that needs
	 * this shares its thread with the monitor.
	 *
	 * <p>An instrument with no rows is simply absent from the result.
	 */
	Map<String, LocalDate> earliestDates(List<String> isins);

	/**
	 * Whether a suspected split falls inside a closed date range.
	 *
	 * <p>The question a window asks before presenting a figure: prices either side of a split are
	 * on different scales, so a change measured across one is wrong by the split ratio.
	 */
	boolean hasSuspectedSplitBetween(String isin, LocalDate fromInclusive, LocalDate toInclusive);

	/** The observed extremes across a closed date range, or empty when it holds no rows. */
	Optional<PriceExtremes> extremes(String isin, LocalDate fromInclusive, LocalDate toInclusive);
}
