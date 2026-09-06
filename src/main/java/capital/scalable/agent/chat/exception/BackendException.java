package capital.scalable.agent.chat.exception;

/** The backend could not produce an answer. */
public class BackendException extends RuntimeException {

	/**
	 * Whether the conversation was already lost when this failure happened.
	 *
	 * <p>Set when a resume was refused and the fresh retry failed too: the answer is gone either
	 * way, but the caller still has to forget a pointer the CLI has rejected — otherwise every
	 * later question inside the window retries the same dead conversation.
	 */
	private final boolean continuityLost;

	/**
	 * The tools the CLI refused, when the run both refused one and failed.
	 *
	 * <p>The answer is lost either way, but a refusal is exactly what explains the failure, and
	 * this was the one path that discarded it: {@code Parsed} carried the names and the throw
	 * kept only the text.
	 */
	private final java.util.List<String> refusals;

	public BackendException(String message) {
		this(message, false);
	}

	public BackendException(String message, boolean continuityLost) {
		this(message, continuityLost, java.util.List.of());
	}

	public BackendException(String message, boolean continuityLost,
			java.util.List<String> refusals) {
		super(message);
		this.continuityLost = continuityLost;
		this.refusals = java.util.List.copyOf(refusals);
	}

	/** The tools refused during the failed run, empty when none was. */
	public java.util.List<String> refusals() {
		return this.refusals;
	}

	public BackendException(String message, Throwable cause) {
		super(message, cause);
		this.continuityLost = false;
		this.refusals = java.util.List.of();
	}

	public boolean isContinuityLost() {
		return this.continuityLost;
	}
}
