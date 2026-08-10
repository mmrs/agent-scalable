package capital.scalable.agent.schedule.exception;

/**
 * The store could not be reached, so the cycle cannot proceed safely.
 *
 * <p>Deliberately not recoverable in place. Persistence is not incidental to alerting — it is what
 * stops the same alert being sent every cycle — so a cycle that cannot record what it said must
 * stop rather than carry on and hope.
 */
public class StoreUnavailableException extends RuntimeException {

	public StoreUnavailableException(String message, Throwable cause) {
		super(message, cause);
	}
}
