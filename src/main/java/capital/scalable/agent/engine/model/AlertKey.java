package capital.scalable.agent.engine.model;

/**
 * What a reading is about: one instrument, one kind of memory.
 *
 * <p>Typed rather than a concatenated {@code "isin|ACTION"} string, so the store maps fields
 * instead of parsing, and the pruner compares values instead of matching suffixes.
 *
 * <p>The kind also fixes the reading's unit: {@link Kind#SELL} and {@link Kind#BUY} record the
 * P/L percentage the alert fired at; {@link Kind#WATCHANCHOR} records the anchor <em>price</em>,
 * because a watched name that is not held has no basis to express a percentage against.
 */
public record AlertKey(String isin, Kind kind) {

	/** The closed set of memories the agent keeps per instrument. */
	public enum Kind {

		SELL,

		BUY,

		/** The price a watchlist move is measured from — distinct from any verdict's memory. */
		WATCHANCHOR
	}

	/**
	 * The key an actionable verdict records under. A HOLD has no reading to remember, so asking
	 * for its key is a programming error and fails loudly rather than minting one.
	 */
	public static AlertKey of(Verdict verdict) {
		return new AlertKey(verdict.isin(), Kind.valueOf(verdict.action().name()));
	}

	public static AlertKey watchAnchor(String isin) {
		return new AlertKey(isin, Kind.WATCHANCHOR);
	}
}
