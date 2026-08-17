package capital.scalable.agent.engine.model;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * An instrument being watched but not held.
 *
 * <p>No cost basis and no quantity, so it can never produce a verdict — only "this moved".
 *
 * @param staleQuote the broker flagged the quote as out of date; such a price is skipped rather
 *     than compared, because it unfreezes in one jump that would read as an intraday move that
 *     never happened
 * @param previousClose yesterday's close, or null when the broker did not supply one. A watched
 *     name has no cost basis, so this is the only thing that can put its current price in any
 *     context at all.
 */
public record WatchItem(
		String isin,
		String name,
		String ticker,
		BigDecimal price,
		String currency,
		boolean staleQuote,
		BigDecimal previousClose) {

	public WatchItem(String isin, String name, String ticker, BigDecimal price, String currency,
			boolean staleQuote) {
		this(isin, name, ticker, price, currency, staleQuote, null);
	}

	/** The day's move, or null when there is nothing to measure it against. */
	public BigDecimal dayChangePercent() {
		if (Objects.isNull(this.price) || Objects.isNull(this.previousClose)
				|| this.previousClose.compareTo(BigDecimal.ZERO) <= 0) {
			return null;
		}
		return this.price.subtract(this.previousClose)
				.divide(this.previousClose, Decimals.MATH)
				.multiply(new BigDecimal("100"));
	}
}
