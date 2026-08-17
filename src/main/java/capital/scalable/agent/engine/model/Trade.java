package capital.scalable.agent.engine.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * One executed trade from the broker's history.
 *
 * @param amount the trade's consideration as the broker reported it — quantity times price, with
 *     order fees arriving as separate cash transactions, never inside this figure. The ledger
 *     takes its absolute value, so a buy recorded negative and one recorded positive behave the same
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
	 * <p>Gross of fees, like {@code amount} itself: order fees are separate cash rows, so this is
	 * the execution price and not the all-in cost per share.
	 */
	public BigDecimal pricePerShare() {
		if (Objects.isNull(this.quantity) || this.quantity.compareTo(BigDecimal.ZERO) == 0) {
			return null;
		}
		return this.amount.abs().divide(this.quantity, Decimals.MATH);
	}
}
