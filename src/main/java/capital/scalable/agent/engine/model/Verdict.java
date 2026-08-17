package capital.scalable.agent.engine.model;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * What to do about one holding, and the arithmetic behind it.
 *
 * <p>Carries its own evidence: the cost basis, the current price, the thresholds that applied and
 * the distance to the line that matters. A suggestion without those is not reviewable.
 *
 * @param muted whether alerting is suppressed for this instrument
 * @param distancePercent points to the line that matters; always positive, {@code toward} names
 *     which line and which direction
 * @param toward which line {@code distancePercent} refers to
 */
public record Verdict(
		String isin,
		String name,
		String ticker,
		Action action,
		boolean muted,
		BigDecimal quantity,
		BigDecimal price,
		BigDecimal averageCost,
		BigDecimal value,
		BigDecimal profitLossAbsolute,
		BigDecimal profitLossPercent,
		BigDecimal sellPercent,
		BigDecimal buyPercent,
		BigDecimal sellAt,
		BigDecimal buyAt,
		BigDecimal distancePercent,
		Toward toward,
		String note) {

	/** Which line {@link #distancePercent} is measured against. */
	public enum Toward {
		PAST_SELL_LEVEL,
		PAST_BUY_LEVEL,
		GAIN_FROM_SELL,
		DROP_FROM_BUY,
		/** Past the sell line, held back only by the minimum-gain floor. */
		BELOW_MIN_GAIN,
		/** No quote, so no distance to any line. */
		NOT_EVALUATED
	}

	/**
	 * Whether this verdict should raise an alert.
	 *
	 * <p>Deliberately separate from {@link #action()}: a muted SELL keeps its action so a report
	 * still shows it, while never alerting. Collapsing the two would make a silenced rule
	 * indistinguishable from one that did not trigger.
	 */
	public boolean actionable() {
		return (this.action == Action.SELL || this.action == Action.BUY) && !this.muted;
	}

	/** True when the holding had no quote and so was reported rather than judged. */
	public boolean evaluated() {
		return Objects.nonNull(this.profitLossPercent);
	}
}
