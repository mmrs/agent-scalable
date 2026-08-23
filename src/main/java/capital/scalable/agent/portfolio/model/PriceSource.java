package capital.scalable.agent.portfolio.model;

/**
 * Where a stored day came from.
 *
 * <p>Worth keeping because the two carry different figures. An observed day has a full bar; a
 * seeded one has a close and nothing else, because the broker's chart series has no high or low at
 * any timeframe.
 *
 * <p>It also makes a split diagnosable: chart history is adjusted as of the moment it was fetched,
 * observed prices never are, so a store holding both can be asked which is which.
 */
public enum PriceSource {

	/** The monitor watched this day. Full bar. */
	OBSERVED,

	/** Seeded from {@code broker chart}. Close only. */
	CHART
}
