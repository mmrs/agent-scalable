package capital.scalable.agent.portfolio.model;

/**
 * What an implausible day-over-day gap was taken to be.
 *
 * <p>The distinction is not cosmetic: the two demand opposite handling. A split puts the prices
 * either side of that day on different scales, so every window crossing it must be withheld.
 *
 * <p>A shock means the move happened and the series is sound — withholding anything would hide the
 * very thing worth seeing.
 *
 * <p>Absence is the third state and is spelled {@code null} on the row rather than as a member
 * here — "nothing unusual" is the overwhelming majority of days, and a {@code NONE} constant would
 * invite it being stored.
 */
public enum PriceAnomaly {

	/**
	 * The ratio between the two prices sits within tolerance of a clean fraction, which is what a
	 * split does to a price and what an ordinary move has no reason to do.
	 */
	SUSPECTED_SPLIT,

	/** A large move that lands nowhere near a split ratio, so it is read as real. */
	PRICE_SHOCK
}
