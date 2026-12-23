package capital.scalable.agent.market.exception;

/**
 * A market-data call that failed.
 *
 * <p>Messages name the requested URL without its query string. The API token travels as a query
 * parameter, so any message built from the full URL would put a credential into a log line, a
 * console, or a report — places it is never removed from afterwards.
 */
public class MarketDataException extends RuntimeException {

	public MarketDataException(String message) {
		super(message);
	}

	public MarketDataException(String message, Throwable cause) {
		super(message, cause);
	}

	/**
	 * The provider was never reached, or never answered — a timeout or a dropped connection.
	 *
	 * <p>Not a refusal: the next attempt may well succeed, and nothing about the symbol is wrong.
	 */
	public static class Unreachable extends MarketDataException {

		public Unreachable(String message, Throwable cause) {
			super(message, cause);
		}
	}

	/** The key itself was refused, so every further call would be too. */
	public static class RejectedKey extends Unreachable {

		public RejectedKey(String path) {
			super("HTTP 401 from " + path + ": the provider refuses FINNHUB_API_KEY; check it", null);
		}
	}

	/** No API key is configured, so the feature is unavailable rather than broken. */
	public static class MissingApiKey extends MarketDataException {

		public MissingApiKey() {
			super("No finance API key is configured. Add FINNHUB_API_KEY to secret/prod.yaml — "
					+ "sign up free at https://finnhub.io/register. Everything that does not need "
					+ "market data continues to work.");
		}
	}
}
