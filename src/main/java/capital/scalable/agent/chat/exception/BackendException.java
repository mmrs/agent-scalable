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

	public BackendException(String message) {
		this(message, false);
	}

	public BackendException(String message, boolean continuityLost) {
		super(message);
		this.continuityLost = continuityLost;
	}

	public BackendException(String message, Throwable cause) {
		super(message, cause);
		this.continuityLost = false;
	}

	public boolean isContinuityLost() {
		return this.continuityLost;
	}
}
