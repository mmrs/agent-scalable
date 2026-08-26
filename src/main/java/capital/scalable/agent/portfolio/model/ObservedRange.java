package capital.scalable.agent.portfolio.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * One window's observed range: the extremes, or a stated reason there are none.
 *
 * <p>The reasons must never render alike, for the reason {@link WindowChange} gives of its own.
 * "Not enough history yet" says the window opened before capture did, and fixes itself.
 *
 * <p>"A suspected split falls inside this window" is a refusal: the high and the low would be
 * drawn from two different price scales, so the span is wrong by the split ratio and waiting will
 * not lift it.
 *
 * @param extremes the high and low actually observed, or null when the range is declined
 */
public record ObservedRange(PriceExtremes extremes, Unavailable unavailable) {

	/** Why a window has no range. */
	public enum Unavailable {

		/** Capture had not been running when this window opened, so its span is not covered. */
		NOT_ENOUGH_HISTORY("not enough history yet"),

		/**
		 * Capture reached back far enough, but laid down no bar inside the window itself.
		 *
		 * <p>Separate from {@link #NOT_ENOUGH_HISTORY}, which would claim a shortage of history
		 * this instrument does not have: a weekend 1d window, or a week the agent was down, has a
		 * year behind it and still nothing to take a high and a low from.
		 */
		NOTHING_RECORDED("no prices recorded in this window"),

		/** A suspected split sits inside the window, so its high and low are on two scales. */
		SUSPECTED_SPLIT(WindowChange.Unavailable.SUSPECTED_SPLIT.reason());

		private final String reason;

		Unavailable(String reason) {
			this.reason = reason;
		}

		public String reason() {
			return this.reason;
		}
	}

	/**
	 * Exactly one of the two, always.
	 *
	 * <p>Both would report {@link #available()} alongside a reason; neither would report a
	 * declined range whose {@link #reason()} is null, which reaches the page as a missing title —
	 * a silently unexplained dash, the one thing this type exists to prevent.
	 */
	public ObservedRange {
		if (Objects.nonNull(extremes) == Objects.nonNull(unavailable)) {
			throw new IllegalArgumentException(
					"a range is either observed or declined with a reason, never both or neither");
		}
	}

	public static ObservedRange of(PriceExtremes extremes) {
		return new ObservedRange(
				Objects.requireNonNull(extremes, "an available range needs its extremes"), null);
	}

	public static ObservedRange unavailable(Unavailable why) {
		return new ObservedRange(null, Objects.requireNonNull(why, "a declined range needs why"));
	}

	public boolean available() {
		return Objects.nonNull(this.extremes);
	}

	/** The reason there is no range, or null when there is one. */
	public String reason() {
		return Objects.isNull(this.unavailable) ? null : this.unavailable.reason();
	}

	// Delegates, so a page reads one shape whichever way the answer went.

	public BigDecimal high() {
		return available() ? this.extremes.high() : null;
	}

	public LocalDate highOn() {
		return available() ? this.extremes.highOn() : null;
	}

	public BigDecimal low() {
		return available() ? this.extremes.low() : null;
	}

	public LocalDate lowOn() {
		return available() ? this.extremes.lowOn() : null;
	}
}
