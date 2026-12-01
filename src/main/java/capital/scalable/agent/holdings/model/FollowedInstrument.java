package capital.scalable.agent.holdings.model;

/**
 * One instrument the console lists under Holdings & Watchlist.
 *
 * @param symbol the market-data symbol, or null when the instrument table has none
 * @param tag what the stored records say it is to the account
 */
public record FollowedInstrument(String isin, String name, String symbol, Tag tag) {

	/** HOLDING: open units in the stored trades, or held at the last earnings sweep. SOLD: traded, nothing left. */
	public enum Tag {
		HOLDING("Holding"), WATCH("Watch"), SOLD("Sold");

		private final String label;

		Tag(String label) {
			this.label = label;
		}

		public String label() {
			return this.label;
		}
	}
}
