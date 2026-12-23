package capital.scalable.agent.schedule.service;

import capital.scalable.agent.broker.exception.BrokerException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Stops the schedule for a while once the broker has refused for rate limiting.
 *
 * <p>{@code RetryPolicy} already backs off, but only inside one call. With nothing spanning cycles
 * a refused agent still starts a fresh cycle every minute and retries each of its four reads —
 * being refused makes it press harder, into thousands of calls the broker goes on refusing.
 *
 * <p>Held in memory on purpose. A restart is a deliberate act by someone who can see the alarm, and
 * a cool-off that survived one would make the agent look dead for reasons the operator cannot see.
 */
public class RateLimitBreakerService {

	/** Read at each trip, so a changed cool-off applies to the next refusal. */
	private final Supplier<Duration> coolOff;

	private final Clock clock;

	/** When cycling may resume; null while closed. Volatile: the scheduler is not the only caller. */
	private volatile Instant openUntil;

	public RateLimitBreakerService(Duration coolOff, Clock clock) {
		this(() -> coolOff, clock);
	}

	public RateLimitBreakerService(Supplier<Duration> coolOff, Clock clock) {
		this.coolOff = coolOff;
		this.clock = clock;
	}

	/** Called when the broker reports a rate limit. Later refusals extend the wait from now. */
	public void trip() {
		this.openUntil = this.clock.instant().plus(Objects.requireNonNullElse(this.coolOff.get(),
				Duration.ZERO));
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

	/** For a read that waited behind another: the pause may have begun meanwhile. */
	public void refuseIfOpen() {
		if (isOpen()) {
			throw new BrokerException.Paused("This read was not sent; reads resume in "
					+ secondsRemaining() + "s.");
		}
	}

	/** Whole seconds remaining, for the skip reason a person reads. */
	public long secondsRemaining() {
		Instant until = this.openUntil;
		return Objects.isNull(until) ? 0
				: Math.max(0, Duration.between(this.clock.instant(), until).toSeconds());
	}
}
