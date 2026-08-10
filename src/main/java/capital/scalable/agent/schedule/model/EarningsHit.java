package capital.scalable.agent.schedule.model;

import java.math.BigDecimal;

/**
 * One instrument reporting on the day being checked.
 *
 * <p>Deliberately carries prices and percentages only. There is no share count and no position
 * value on it, so the card built from it satisfies the privacy boundary by construction rather
 * than by remembering to redact — which is why an earnings card, unlike a verdict alert, needs no
 * separate reduced form for the relay.
 *
 * @param horizon {@code today} or {@code tomorrow} — which day was checked, so an early-warning
 *     hit never reads as something that already happened
 * @param reported whether results are actually out, taken from the presence of an actual EPS
 *     figure and never from the calendar date
 * @param estimatedDate the provider only estimated when this company reports
 * @param portfolioPnlPercent the holding's unrealized percentage, or null for a watchlist name,
 *     which has no cost basis for one to mean anything against
 */
public record EarningsHit(
		String isin,
		String name,
		String ticker,
		String horizon,
		boolean reported,
		boolean estimatedDate,
		BigDecimal changePercent,
		BigDecimal price,
		BigDecimal previousPrice,
		int priceLookbackDays,
		String currency,
		BigDecimal epsEstimate,
		BigDecimal epsActual,
		BigDecimal portfolioPnlPercent,
		boolean held) {

	/** "Apple Inc (AAPL)" — the full display subject, used by the on-device banner. */
	public String subject() {
		return this.ticker == null || this.ticker.isBlank() ? this.name
				: this.name + " (" + this.ticker + ")";
	}
}
