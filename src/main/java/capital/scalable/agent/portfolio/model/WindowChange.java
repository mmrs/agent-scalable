package capital.scalable.agent.portfolio.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * One window's answer: a change, or a stated reason there is none.
 *
 * <p>The two unavailable reasons must never render alike. "No baseline yet" says the agent has not
 * been running long enough, and fixes itself.
 *
 * <p>"A suspected split falls inside this window" says the stored prices are on two scales and the
 * figure would be wrong by the split ratio — a withheld answer, not a missing one. One blank cell
 * for both loses the distinction the reader needs.
 *
 * @param baselineOn the day the baseline actually came from, which is not always the day asked
 *     for — a weekend, a holiday or an outage moves it. Reported alongside the figure, so a
 *     "1 year" change measured from a day either side of the anniversary says so.
 */
public record WindowChange(
		PriceWindow window,
		BigDecimal percent,
		BigDecimal baselinePrice,
		LocalDate baselineOn,
		Unavailable unavailable) {

	/** Why a window has no figure. */
	public enum Unavailable {

		/** Capture has not been running long enough to hold a baseline this old. */
		NO_BASELINE("no history that far back yet"),

		/**
		 * The broker did not quote the instrument, so there is nothing to measure from today.
		 *
		 * <p>Separate from {@link #NO_BASELINE} because the cure is different: history accumulates
		 * on its own, a missing quote never does.
		 */
		NOT_PRICED("no current price for this instrument"),

		/** A suspected split sits inside the window, so any change across it is wrong. */
		SUSPECTED_SPLIT("suspected split in this window");

		private final String reason;

		Unavailable(String reason) {
			this.reason = reason;
		}

		public String reason() {
			return this.reason;
		}
	}

	public static WindowChange of(PriceWindow window, BigDecimal percent, BigDecimal baselinePrice,
			LocalDate baselineOn) {
		return new WindowChange(window, percent, baselinePrice, baselineOn, null);
	}

	public static WindowChange unavailable(PriceWindow window, Unavailable why) {
		return new WindowChange(window, null, null, null, why);
	}

	public boolean available() {
		return Objects.isNull(this.unavailable);
	}

	/** The reason there is no figure, or null when there is one. */
	public String reason() {
		return Objects.isNull(this.unavailable) ? null : this.unavailable.reason();
	}
}
