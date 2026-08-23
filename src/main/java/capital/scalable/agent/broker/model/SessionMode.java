package capital.scalable.agent.broker.model;

/**
 * What is actually known about the broker session.
 *
 * <p>{@link #UNKNOWN} is a real answer, not a placeholder for one. A false READ-ONLY badge is
 * worse than no badge: it tells the user a guarantee has been verified when nothing was checked.
 * Nothing may default to {@link #READ_ONLY}.
 */
public enum SessionMode {

	/** The broker confirmed the session cannot write. */
	READ_ONLY("READ-ONLY"),

	/** The broker confirmed the session can write — a state the user should correct. */
	READ_WRITE("READ-WRITE"),

	NOT_LOGGED_IN("NOT LOGGED IN"),

	NOT_INSTALLED("CLI NOT INSTALLED"),

	NOT_ALLOWLISTED("NOT ALLOWLISTED"),

	/** The call succeeded but said nothing about scope, or could not be interpreted. */
	UNKNOWN("UNKNOWN");

	private final String label;

	SessionMode(String label) {
		this.label = label;
	}

	/** The badge text stamped on every artifact. */
	public String label() {
		return this.label;
	}

	/**
	 * Whether the CLI can read the account at all.
	 *
	 * <p>{@link #UNKNOWN} counts as usable, deliberately. This CLI does not report scope, so
	 * UNKNOWN is the ordinary healthy answer — treating it as broken would raise an alarm that
	 * could never clear, which is how an amber badge stops being read.
	 *
	 * <p>Not a claim about what the session may <em>do</em>. READ-WRITE is usable and still a state
	 * the user should correct; that is a different question from whether the agent can work.
	 */
	public boolean usable() {
		return this != NOT_LOGGED_IN && this != NOT_INSTALLED && this != NOT_ALLOWLISTED;
	}
}
