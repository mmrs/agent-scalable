package capital.scalable.agent.chat;

/** The backend could not produce an answer. */
public class BackendException extends RuntimeException {

	public BackendException(String message) {
		super(message);
	}

	public BackendException(String message, Throwable cause) {
		super(message, cause);
	}
}
