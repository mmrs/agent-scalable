package capital.scalable.agent.config;

import java.math.BigDecimal;

import jakarta.validation.constraints.NotNull;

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
		BigDecimal sellProfitPct,

		/** Down at least this percent against average cost → BUY. */
		@NotNull(message = "verdict.buy-dip-pct is required — thresholds are never defaulted in code")
		BigDecimal buyDipPct,

		/** A SELL worth less than this in absolute terms is not worth raising. */
		@NotNull(message = "verdict.min-abs-gain is required — thresholds are never defaulted in code")
		BigDecimal minAbsGain,

		/** SELL already alerted: re-alert once the reading has risen this many points. */
		@NotNull(message = "verdict.sell-realert-up-pct is required — thresholds are never defaulted in code")
		BigDecimal sellRealertUpPct,

		/** SELL already alerted: re-alert once the reading has fallen this many points. */
		@NotNull(message = "verdict.sell-realert-down-pct is required — thresholds are never defaulted in code")
		BigDecimal sellRealertDownPct,

		/** BUY already alerted: re-alert once the dip has recovered this many points. */
		@NotNull(message = "verdict.buy-realert-up-pct is required — thresholds are never defaulted in code")
		BigDecimal buyRealertUpPct,

		/** BUY already alerted: re-alert once the dip has deepened this many points. */
		@NotNull(message = "verdict.buy-realert-down-pct is required — thresholds are never defaulted in code")
		BigDecimal buyRealertDownPct) {
}
