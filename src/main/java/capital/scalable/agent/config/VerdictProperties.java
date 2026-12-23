package capital.scalable.agent.config;

import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Negative;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

/**
 * The thresholds that decide SELL, BUY and HOLD.
 *
 * <p>Every field is {@code @NotNull} with no default. A missing value fails startup naming the
 * property, rather than falling back to something plausible — a threshold quietly defaulted is a
 * wrong suggestion about real money, and Spring's relaxed binding would otherwise supply one.
 *
 * <p>{@code BigDecimal} throughout: this is money, and the Python engine's epsilon workaround for
 * IEEE-754 does not carry over (design D8).
 */
public record VerdictProperties(

		/** Up at least this percent against average cost → SELL. */
		@NotNull(message = "verdict.sell-profit-pct is required — thresholds are never defaulted in code")
		@PositiveOrZero(message = "verdict.sell-profit-pct cannot be negative: it is the gain a SELL starts at")
		BigDecimal sellProfitPct,

		/** Down at least this percent against average cost → BUY. */
		@NotNull(message = "verdict.buy-dip-pct is required — thresholds are never defaulted in code")
		@Negative(message = "verdict.buy-dip-pct must be below zero: it is the loss a BUY starts at, such as -7")
		BigDecimal buyDipPct,

		/** A SELL worth less than this in absolute terms is not worth raising. */
		@NotNull(message = "verdict.min-abs-gain is required — thresholds are never defaulted in code")
		@PositiveOrZero(message = "verdict.min-abs-gain cannot be negative")
		BigDecimal minAbsGain,

		/** How an already-alerted holding speaks again — ladders, not scalars. */
		@Valid @NotNull(message = "verdict.realert is required — re-alert gates are never defaulted in code")
		RealertProperties realert) {

	/**
	 * The re-alert ladders per verdict kind, and the retrace that ends a run.
	 *
	 * <p>Movement-based throughout: rungs are selected by consecutive fires, and the run ends by
	 * reversal, retrace or losing standing — never by elapsed time.
	 */
	public record RealertProperties(

			@Valid @NotNull(message = "verdict.realert.sell is required — re-alert gates are never defaulted in code")
			LadderProperties sell,

			@Valid @NotNull(message = "verdict.realert.buy is required — re-alert gates are never defaulted in code")
			LadderProperties buy,

			/** A run ends when the reading gives back this percent of its travel. */
			@NotNull(message = "verdict.realert.run-reset-retrace-pct is required — the retrace is never defaulted in code")
			@Positive(message = "verdict.realert.run-reset-retrace-pct must be positive")
			BigDecimal runResetRetracePct) {
	}
}
