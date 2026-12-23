package capital.scalable.agent.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import capital.scalable.agent.ingest.service.PriceBackfillService;

/**
 * The daily price bar kept for every tracked instrument, and how a gap in it is read.
 *
 * <p>Its own prefix rather than a nested record, for the reason {@code agent.earnings} has one:
 * this is a capability with a lifecycle of its own, not a knob on the monitor that happens to
 * feed it.
 */
@Validated
@ConfigurationProperties(prefix = "agent.prices")
public record PriceProperties(

		/**
		 * The day-over-day move, in percent, beyond which a gap is classified rather than believed.
		 *
		 * <p>Capped below 50 in validation, not merely by convention: a 2-for-1 split halves the
		 * price exactly, so a threshold at or above 50 would never examine the commonest split
		 * there is, and the feature would look like it worked while missing them.
		 */
		@NotNull(message = "agent.prices.implausible-move-pct is required")
		@Positive(message = "agent.prices.implausible-move-pct must be positive")
		@DecimalMax(value = "50", inclusive = false,
				message = "agent.prices.implausible-move-pct must stay below 50 — a 2-for-1 split "
						+ "halves the price exactly, and a threshold at or above 50 never sees one")
		BigDecimal implausibleMovePct,

		/**
		 * How near the ratio between two prices must fall to a clean fraction before the gap is
		 * read as a split rather than a real move.
		 *
		 * <p>Expressed as a proportion: {@code 0.03} admits a ratio within 3% of 1/2, 1/4, 10 and
		 * the rest. Never zero — a split lands on an ordinary trading day, so the observed ratio
		 * carries that day's drift with it.
		 */
		@NotNull(message = "agent.prices.split-ratio-tolerance is required")
		@Positive(message = "agent.prices.split-ratio-tolerance must be positive")
		@DecimalMax(value = "0.5", inclusive = false,
				message = "agent.prices.split-ratio-tolerance must stay well below 0.5 — a "
						+ "tolerance that wide makes every large move a suspected split")
		BigDecimal splitRatioTolerance,

		/**
		 * The change columns the brief offers, in days, in the order they appear.
		 *
		 * <p>Configuration rather than code: which spans a reader wants is a preference, and adding
		 * one should not be a deploy of new classes.
		 *
		 * <p>Year-to-date is offered beside these and is deliberately not expressible here — it
		 * measures from 31 December, where 365 days is a rolling year.
		 */
		@NotEmpty(message = "agent.prices.change-windows is required — name at least one span in days")
		List<@Positive(message = "every agent.prices.change-windows entry must be a positive "
				+ "number of days") Integer> changeWindows,

		/**
		 * How many of those columns a reader sees before choosing, counted from the front.
		 *
		 * <p>What the report looks like when it is opened and nothing is touched. Zero is allowed
		 * and means every column starts hidden.
		 *
		 * <p>Counts the year-to-date column too, which is why it may exceed the list above by one:
		 * YTD is offered after the configured spans, and a cap that stopped short of it left no
		 * way to open the brief with year-to-date showing.
		 */
		@NotNull(message = "agent.prices.default-columns is required")
		@PositiveOrZero(message = "agent.prices.default-columns cannot be negative")
		Integer defaultColumns,

		/**
		 * How long the seed waits between instruments, on top of the client's own interval.
		 *
		 * <p>The broker states no quota; it refuses at roughly 54 calls in 55 seconds, which is
		 * where {@code min-request-interval} alone lands a sustained run — so a seed on that
		 * interval alone rides the edge and loses a name to it.
		 */
		@NotNull(message = "agent.prices.backfill-pause is required")
		Duration backfillPause,

		/** The timeframe a scheduled top-up seeds with — one of the daily ones. */
		@NotNull(message = "agent.prices.backfill-timeframe is required")
		String backfillTimeframe,

		/**
		 * How many names one top-up pass seeds. Zero switches it off.
		 *
		 * <p>Small deliberately: the pass rides a tick that shares the one scheduler thread with
		 * the monitor, so a long one stalls a cycle and the capture inside it.
		 */
		@NotNull(message = "agent.prices.backfill-batch is required")
		@PositiveOrZero(message = "agent.prices.backfill-batch cannot be negative")
		Integer backfillBatch,

		/**
		 * How much of a timeframe's trading days must be held before it counts as covered.
		 *
		 * <p>A fraction rather than a date comparison: one oldest row says nothing about the gaps
		 * behind it.
		 *
		 * <p>Below 100 because the expected count comes from calendar days, and the exchange
		 * closes for holidays the agent keeps no calendar of — 180 days is 128 weekdays, and the
		 * broker returns 127.
		 */
		@NotNull(message = "agent.prices.backfill-coverage-pct is required")
		@Positive(message = "agent.prices.backfill-coverage-pct must be positive")
		@DecimalMax(value = "100", message = "agent.prices.backfill-coverage-pct cannot exceed 100 "
				+ "— the expected count already ignores exchange holidays")
		BigDecimal backfillCoveragePct,

		/**
		 * How long an answer that left the window short stands. Capture stops for a name dropped from
		 * the watchlist, and the hole it leaves is one the broker can fill.
		 */
		@NotNull(message = "agent.prices.backfill-answer-stands is required")
		Duration backfillAnswerStands) {

	/**
	 * How many columns the brief actually offers: the distinct spans, plus year-to-date.
	 *
	 * <p>Distinct, because a repeated entry collapses into one column. Counting the raw list let
	 * {@code [1, 1, 7]} pass a cap of three and then select year-to-date — the one arrangement no
	 * correct configuration can produce, reached by a typo.
	 */
	public int offeredColumns() {
		return Objects.isNull(this.changeWindows)
				? 1 : (int) this.changeWindows.stream().distinct().count() + 1;
	}

	/**
	 * Refused at startup rather than rendered as a surprise: asking for more default columns than
	 * exist is a typo, and silently showing all of them would hide it.
	 */
	@AssertTrue(message = "agent.prices.default-columns cannot exceed the number of columns the "
			+ "brief offers — the distinct agent.prices.change-windows entries plus year-to-date")
	public boolean isDefaultWithinTheWindows() {
		return Objects.isNull(this.changeWindows) || Objects.isNull(this.defaultColumns)
				|| this.defaultColumns <= offeredColumns();
	}

	/**
	 * Only a daily timeframe has a span; any other reads every instrument as covered and backfill
	 * stops without a word. Checked here so a sync refuses it as startup does.
	 */
	@AssertTrue(message = "agent.prices.backfill-timeframe must be a daily timeframe, which "
			+ "returns one point per trading day")
	public boolean isBackfillTimeframeDaily() {
		return Objects.isNull(this.backfillTimeframe)
				|| PriceBackfillService.isDailyTimeframe(this.backfillTimeframe);
	}
}
