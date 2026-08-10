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
}
