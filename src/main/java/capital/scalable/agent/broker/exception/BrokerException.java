package capital.scalable.agent.broker.exception;

/**
 * A broker call that failed, in a form a caller can act on.
 *
 * <p>The subtypes are mutually distinguishable because the right response differs entirely: an
 * expired session needs the user, a rate limit needs patience, an un-allow-listed installation needs
 * an email to the broker. Collapsed into one error, the agent would tell the user the wrong thing.
 */
public class BrokerException extends RuntimeException {

	public BrokerException(String message) {
		super(message);
	}

	public BrokerException(String message, Throwable cause) {
		super(message, cause);
	}

	/**
	 * No usable session. The agent never resolves this itself — it names the command the user must
	 * run and stops. Absolute rule 2.
	 */
	public static class SessionExpired extends BrokerException {

		public SessionExpired() {
			super("No valid Scalable session. Run this yourself, in your own terminal:\n\n"
					+ "    sc login --local-read-only\n\n"
					+ "The agent will not attempt it — logging in is always supervised.");
		}
	}

	/** The account has not enabled CLI access; a human must turn it on in the Scalable app. */
	public static class NotAllowListed extends BrokerException {

		public NotAllowListed() {
			super("This account has not enabled CLI access. Open the Scalable app, go to "
					+ "Profile > Security > Agentic Investing and enable it there, then sign in "
					+ "again yourself. The agent will do neither for you.");
		}
	}

	/**
	 * The broker says this record does not exist. Distinct from a failed call: the answer arrived
	 * and it was "gone", which is the only ground on which a cached row may be deleted.
	 */
	public static class NotFound extends BrokerException {

		public NotFound(String detail) {
			super(detail.isBlank() ? "The broker has no such record." : detail);
		}
	}

	/** The broker refused for volume. Distinct from failure: the same call may work later. */
	public static class RateLimited extends BrokerException {

		public RateLimited(String detail) {
			super("Scalable rate-limited the request. " + detail);
		}

		/** Whether the broker itself refused, which is what starts the pause. */
		public boolean isRefusal() {
			return true;
		}
	}

	/** Not asked at all, because the pause after a refusal is still running. */
	public static class Paused extends RateLimited {

		private final String said;

		public Paused(String said) {
			super("");
			this.said = said;
		}

		@Override
		public String getMessage() {
			return this.said;
		}

		@Override
		public boolean isRefusal() {
			return false;
		}
	}

	/**
	 * The CLI itself is absent. Distinct from a failing call: nothing broker-side happened at
	 * all, and the remedy is an install, not a login or a retry.
	 */
	public static class NotInstalled extends BrokerException {

		public NotInstalled(String executable, Throwable cause) {
			super("`" + executable + "` is not on PATH. On macOS:\n"
					+ "  brew tap ScalableCapital/tap && brew install scalable-cli\n"
					+ "That formula is macOS-only — elsewhere take the tarball from\n"
					+ "  https://github.com/ScalableCapital/scalable-cli/releases\n"
					+ "then `sc login --local-read-only`.", cause);
		}
	}
}
