package capital.scalable.agent.schedule.service;

import java.util.Optional;

import org.springframework.util.StringUtils;

/**
 * Says once when monitoring breaks, and once when it recovers.
 *
 * <p>A logged failure tells nobody, which is how a broker session stayed dead for days: the only
 * symptom was an absence of alerts, indistinguishable from a quiet market.
 *
 * <p>A state machine rather than a log line because a dead session fails every cycle — announcing
 * each would send ~1,440 messages a day and train the reader to swipe past the real one. First
 * failure counts, since {@code RetryPolicy} has already absorbed the transient ones.
 */
public class MonitorHealthService {

	private boolean broken;

	private String lastReason = "";

	private String owedRecovery;

	/**
	 * @return the message to send, or empty when this failure is already known
	 */
	public Optional<String> observeFailure(String reason) {
		String detail = !StringUtils.hasText(reason) ? "no detail given" : reason;
		if (this.broken) {
			// Already announced. The reason is kept current so a recovery can say what ended,
			// but a changed reason is still the same outage and does not re-announce.
			this.lastReason = detail;
			return Optional.empty();
		}
		this.broken = true;
		this.lastReason = detail;
		return Optional.of("MONITOR DOWN — cycles are failing and no holding is being watched. "
				+ "Reason: " + detail);
	}

	/** The notice just returned reached nobody: the next failure is announced as if it were the first. */
	public void downNotDelivered() {
		this.broken = false;
	}

	/** The recovery just returned reached nobody: the next success says it again. */
	public void recoveryNotDelivered(String text) {
		this.owedRecovery = text;
	}

	/**
	 * @return the recovery message, or empty when nothing was wrong
	 */
	public Optional<String> observeSuccess() {
		if (!this.broken) {
			Optional<String> again = Optional.ofNullable(this.owedRecovery);
			this.owedRecovery = null;
			return again;
		}
		this.broken = false;
		this.owedRecovery = null;
		String was = this.lastReason;
		this.lastReason = "";
		// Recovery is announced too. Without it the last thing the user heard is that monitoring
		// was down, and silence afterwards reads as still-down rather than as fixed.
		return Optional.of("MONITOR RECOVERED — cycles are completing again. Was: " + was);
	}

}
