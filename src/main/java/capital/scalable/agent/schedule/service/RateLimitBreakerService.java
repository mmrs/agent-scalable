package capital.scalable.agent.schedule.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Stops the schedule for a while once the broker has refused for rate limiting.
 *
 * <p>{@code RetryPolicy} already backs off, but only inside one call. Nothing spanned cycles, so a
 * refused agent still started a fresh cycle every minute and retried each of its four reads —
 * being refused made it press harder, which is how 5 299 broker calls happened on 13.08.2026.
 *
 * <p>Held in memory on purpose. A restart is a deliberate act by someone who can see the alarm, and
 * a cool-off that survived one would make the agent look dead for reasons the operator cannot see.
 */
public class RateLimitBreakerService {

	private final Duration coolOff;

	private final Clock clock;

	/** When cycling may resume; null while closed. Volatile: the scheduler is not the only caller. */
	private volatile Instant openUntil;

	public RateLimitBreakerService(Duration coolOff, Clock clock) {
		this.coolOff = Objects.isNull(coolOff) ? Duration.ZERO : coolOff;
		this.clock = clock;
	}

	/** Called when the broker reports a rate limit. Later refusals extend the wait from now. */
	public void trip() {
		this.openUntil = this.clock.instant().plus(this.coolOff);
	}

	/** Called when a cycle completes, since the limit has evidently cleared. */
	public void reset() {
		this.openUntil = null;
	}

	public boolean isOpen() {
		Instant until = this.openUntil;
		if (Objects.isNull(until)) {
			return false;
		}
		if (!this.clock.instant().isBefore(until)) {
			this.openUntil = null;   // expired; the next cycle is free to read
			return false;
		}
		return true;
	}

	/** Whole seconds remaining, for the skip reason a person reads. */
	public long secondsRemaining() {
		Instant until = this.openUntil;
		return Objects.isNull(until) ? 0
				: Math.max(0, Duration.between(this.clock.instant(), until).toSeconds());
	}
}
