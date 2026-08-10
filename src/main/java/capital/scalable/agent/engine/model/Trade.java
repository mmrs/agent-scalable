package capital.scalable.agent.engine.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One executed trade from the broker's history.
 *
 * @param amount net cash moved, fees included, sign as the broker reported it — the ledger takes
 *     its absolute value, so a buy recorded as negative and one recorded as positive behave the
 *     same
 */
public record Trade(
		LocalDate when,
		String isin,
		String name,
		Kind kind,
		BigDecimal quantity,
		BigDecimal amount) {

	public enum Kind {
		BUY,
		SELL
	}

	/**
	 * Cash per share for this trade, or null when the quantity is zero.
	 *
	 * <p>Fees are already inside {@code amount} on both sides, which is what makes the realized
	 * figure the money actually made rather than a gross price difference.
	 */
	public BigDecimal pricePerShare() {
		if (this.quantity == null || this.quantity.compareTo(BigDecimal.ZERO) == 0) {
			return null;
		}
		return this.amount.abs().divide(this.quantity, Decimals.MATH);
	}
}
