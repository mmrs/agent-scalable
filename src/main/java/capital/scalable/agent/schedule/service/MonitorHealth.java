package capital.scalable.agent.schedule.service;

import java.util.Optional;

/**
 * Says once when monitoring breaks, and once when it recovers.
 *
 * <p>Both systems currently write a failed cycle to a log file and tell nobody. That is how a
 * broker session stayed dead for days without the account's owner knowing: the monitor ran on
 * schedule, failed on schedule, and its only symptom was an absence of alerts — indistinguishable
 * from a quiet market. A monitor whose failure looks exactly like good news is not monitoring.
 *
 * <p>The reason this is a state machine rather than a log statement is the arithmetic. A dead
 * session fails every cycle, so announcing each one sends a message a minute — around 1,440 a day.
 * That is worse than silence, because it trains the reader to swipe the alert away, and the next
 * one to arrive will be a real price crossing. Announce the transition, then stay quiet.
 *
 * <p>Alerting on the first failure rather than after a run of them is deliberate: {@code
 * RetryPolicy} has already retried transient errors before anything reaches here, so a failure that
 * gets this far has survived the mechanism built to absorb blips.
 */
public class MonitorHealth {

	private boolean broken;

	private String lastReason = "";

	/**
	 * @return the message to send, or empty when this failure is already known
	 */
	public Optional<String> observeFailure(String reason) {
		String detail = reason == null || reason.isBlank() ? "no detail given" : reason;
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

	/**
	 * @return the recovery message, or empty when nothing was wrong
	 */
	public Optional<String> observeSuccess() {
		if (!this.broken) {
			return Optional.empty();
		}
		this.broken = false;
		String was = this.lastReason;
		this.lastReason = "";
		// Recovery is announced too. Without it the last thing the user heard is that monitoring
		// was down, and silence afterwards reads as still-down rather than as fixed.
		return Optional.of("MONITOR RECOVERED — cycles are completing again. Was: " + was);
	}

}
