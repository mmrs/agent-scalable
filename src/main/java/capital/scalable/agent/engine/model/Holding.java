package capital.scalable.agent.engine.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * One position, as the engine sees it.
 *
 * <p>{@code price} and {@code averageCost} are nullable because the broker does not always quote
 * an instrument. An unpriced holding is reported, never evaluated — a missing figure must not be
 * silently read as zero.
 *
 * @param isin the instrument identifier the engine keys everything on
 * @param name human-readable instrument name
 * @param ticker exchange ticker, absent for some listings
 * @param quantity shares held
 * @param price current quote, or null when the broker did not supply one
 * @param averageCost blended cost basis, or null when it cannot be determined
 * @param currency the currency of every monetary figure here
 * @param previousClose yesterday's close, or null when none was supplied — which on this account is
 *     the usual case. Of 818 recorded snapshots, 28 carry a value for any holding at all, and every
 *     one of those falls on 30 or 31 July 2026 (548 rows out of 20,427). Stated as what was
 *     recorded rather than as what the broker does: those snapshots are the agent's own normalised
 *     form, whose field is always present and usually null, so they cannot say whether the broker
 *     stopped sending it or started sending it empty. The port carries it either way, so a brief
 *     can show the day's move if it returns; until then the row reads as a dash, which is what the
 *     previous system has been printing too.
 */
public record Holding(
		String isin,
		String name,
		String ticker,
		BigDecimal quantity,
		BigDecimal price,
		BigDecimal averageCost,
		String currency,
		BigDecimal previousClose,
		BigDecimal reportedValue) {

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	/** Without a previous close or a reported value, the shape most callers construct. */
	public Holding(String isin, String name, String ticker, BigDecimal quantity, BigDecimal price,
			BigDecimal averageCost, String currency) {
		this(isin, name, ticker, quantity, price, averageCost, currency, null, null);
	}

	public Holding(String isin, String name, String ticker, BigDecimal quantity, BigDecimal price,
			BigDecimal averageCost, String currency, BigDecimal previousClose) {
		this(isin, name, ticker, quantity, price, averageCost, currency, previousClose, null);
	}

	/**
	 * The day's move as a percentage, or null when it cannot be computed.
	 *
	 * <p>Null rather than zero when there is no previous close. Zero would say the price did not
	 * move, which is a claim; null says nothing was reported, which is the truth.
	 */
	public BigDecimal dayChangePercent() {
		if (this.price == null || this.previousClose == null
				|| this.previousClose.compareTo(BigDecimal.ZERO) <= 0) {
			return null;
		}
		return this.price.subtract(this.previousClose)
				.divide(this.previousClose, Decimals.MATH)
				.multiply(HUNDRED);
	}

	/** The day's move in currency across the whole position, or null when it is unknown. */
	public BigDecimal dayChangeAbsolute() {
		if (this.price == null || this.previousClose == null || this.quantity == null) {
			return null;
		}
		return this.price.subtract(this.previousClose).multiply(this.quantity);
	}

	/**
	 * Market value of the position, or null when it cannot be determined.
	 *
	 * <p>The broker's own figure when it supplied one, and only otherwise the product of quantity
	 * and price. The two disagree in the last fraction of a cent — 9 × 306.575 is 2,759.175 while
	 * the broker reports 2,759.18 — and the broker's is the one to publish, for the same reason the
	 * portfolio total uses its figure rather than a recomputed sum: a number the user can check
	 * against the Scalable app should match it. Computing it would be defensible and would quietly
	 * disagree with the source, which is the worse failure of the two.
	 *
	 * <p>Verdicts are unaffected either way — no threshold reads this — which is why it was safe to
	 * settle by preference rather than by correctness.
	 */
	public BigDecimal value() {
		if (this.reportedValue != null) {
			return this.reportedValue;
		}
		return (this.price == null || this.quantity == null) ? null : this.quantity.multiply(this.price);
	}

	/** Profit or loss in currency, or null when there is no cost basis or no quote. */
	public BigDecimal unrealizedAbsolute() {
		if (this.price == null || this.averageCost == null || this.quantity == null) {
			return null;
		}
		return this.price.subtract(this.averageCost).multiply(this.quantity);
	}

	/**
	 * Profit or loss as a percentage of cost, or null when it cannot be computed.
	 *
	 * <p>A zero cost basis yields null rather than an infinity: a position that cost nothing has
	 * no meaningful percentage return, and reporting one would be an invented number.
	 */
	public BigDecimal unrealizedPercent() {
		if (this.price == null || this.averageCost == null
				|| this.averageCost.compareTo(BigDecimal.ZERO) == 0) {
			return null;
		}
		return this.price.subtract(this.averageCost)
				.divide(this.averageCost, Decimals.MATH)
				.multiply(HUNDRED);
	}

	/** The price at which the given percentage move against cost would be reached. */
	public BigDecimal priceAtPercent(BigDecimal percent) {
		if (this.averageCost == null || this.averageCost.compareTo(BigDecimal.ZERO) == 0) {
			return null;
		}
		return this.averageCost
				.multiply(BigDecimal.ONE.add(percent.divide(HUNDRED, Decimals.MATH)))
				.setScale(6, RoundingMode.HALF_UP)
				.stripTrailingZeros();
	}
}
