package capital.scalable.agent.engine.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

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
 * @param previousClose yesterday's close, or null — the usual case on this account, where only 28
 *     of 818 recorded snapshots carry one at all. Carried anyway so a brief can show the day's move
 *     if it returns; until then the row reads as a dash.
 * @param staleQuote the broker flagged the quote as out of date, as {@code WatchItem} carries it.
 *     Read by price capture, which must not file a frozen price as a close. Verdicts ignore it,
 *     deliberately — changing that would be a different decision from this one.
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
		BigDecimal reportedValue,
		boolean staleQuote) {

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	/** Without a previous close or a reported value, the shape most callers construct. */
	public Holding(String isin, String name, String ticker, BigDecimal quantity, BigDecimal price,
			BigDecimal averageCost, String currency) {
		this(isin, name, ticker, quantity, price, averageCost, currency, null, null, false);
	}

	public Holding(String isin, String name, String ticker, BigDecimal quantity, BigDecimal price,
			BigDecimal averageCost, String currency, BigDecimal previousClose) {
		this(isin, name, ticker, quantity, price, averageCost, currency, previousClose, null, false);
	}

	/**
	 * The full position with no staleness reported — every caller that predates the flag.
	 *
	 * <p>Defaults to fresh rather than stale on purpose: a caller that cannot say is not asserting
	 * the quote is frozen, and treating silence as staleness would drop prices nobody doubted.
	 */
	public Holding(String isin, String name, String ticker, BigDecimal quantity, BigDecimal price,
			BigDecimal averageCost, String currency, BigDecimal previousClose,
			BigDecimal reportedValue) {
		this(isin, name, ticker, quantity, price, averageCost, currency, previousClose,
				reportedValue, false);
	}

	/**
	 * The day's move as a percentage, or null when it cannot be computed.
	 *
	 * <p>Null rather than zero when there is no previous close. Zero would say the price did not
	 * move, which is a claim; null says nothing was reported, which is the truth.
	 */
	public BigDecimal dayChangePercent() {
		if (Objects.isNull(this.price) || Objects.isNull(this.previousClose)
				|| this.previousClose.compareTo(BigDecimal.ZERO) <= 0) {
			return null;
		}
		return this.price.subtract(this.previousClose)
				.divide(this.previousClose, Decimals.MATH)
				.multiply(HUNDRED);
	}

	/** The day's move in currency across the whole position, or null when it is unknown. */
	public BigDecimal dayChangeAbsolute() {
		if (Objects.isNull(this.price) || Objects.isNull(this.previousClose)
				|| Objects.isNull(this.quantity)) {
			return null;
		}
		return this.price.subtract(this.previousClose).multiply(this.quantity);
	}

	/**
	 * Market value of the position, or null when it cannot be determined.
	 *
	 * <p>The broker's own figure when it supplied one, otherwise quantity × price. The two disagree in
	 * the last fraction of a cent — 9 × 306.575 is 2,759.175, the broker says 2,759.18 — and the
	 * broker's is what to publish: a number the user checks against the Scalable app should match it.
	 *
	 * <p>Verdicts are unaffected either way — no threshold reads this — which is why it was safe to
	 * settle by preference rather than by correctness.
	 */
	public BigDecimal value() {
		if (Objects.nonNull(this.reportedValue)) {
			return this.reportedValue;
		}
		return (Objects.isNull(this.price) || Objects.isNull(this.quantity))
				? null : this.quantity.multiply(this.price);
	}

	/** Profit or loss in currency, or null when there is no cost basis or no quote. */
	public BigDecimal unrealizedAbsolute() {
		if (Objects.isNull(this.price) || Objects.isNull(this.averageCost)
				|| Objects.isNull(this.quantity)) {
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
		if (Objects.isNull(this.price) || Objects.isNull(this.averageCost)
				|| this.averageCost.compareTo(BigDecimal.ZERO) == 0) {
			return null;
		}
		return this.price.subtract(this.averageCost)
				.divide(this.averageCost, Decimals.MATH)
				.multiply(HUNDRED);
	}

	/** The price at which the given percentage move against cost would be reached. */
	public BigDecimal priceAtPercent(BigDecimal percent) {
		if (Objects.isNull(this.averageCost) || this.averageCost.compareTo(BigDecimal.ZERO) == 0) {
			return null;
		}
		return this.averageCost
				.multiply(BigDecimal.ONE.add(percent.divide(HUNDRED, Decimals.MATH)))
				.setScale(6, RoundingMode.HALF_UP)
				.stripTrailingZeros();
	}
}
