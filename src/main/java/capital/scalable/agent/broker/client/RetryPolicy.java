package capital.scalable.agent.broker.client;

import java.time.Duration;
import java.util.function.Supplier;

import capital.scalable.agent.broker.exception.BrokerException;

/**
 * How a broker call is retried, and how a rate limit is treated differently.
 *
 * <p>The distinction is the point. A timeout is worth retrying promptly — the call may simply have
 * been unlucky. A rate limit means the broker has explicitly said "too many", and retrying at the
 * ordinary cadence is not persistence but the same mistake faster. So it waits several times
 * longer, and lengthens with each refusal.
 *
 * <p>Three things are never retried, because repeating them cannot succeed and might do harm:
 * a refused command, an expired session, and an un-allow-listed installation. Each needs a person,
 * not another attempt.
 */
public class RetryPolicy {

	private final int attempts;

	private final Duration backoff;

	private final int rateLimitMultiplier;

	private final Sleeper sleeper;

	public RetryPolicy(int attempts, Duration backoff, int rateLimitMultiplier) {
		this(attempts, backoff, rateLimitMultiplier, Thread::sleep);
	}

	RetryPolicy(int attempts, Duration backoff, int rateLimitMultiplier, Sleeper sleeper) {
		this.attempts = Math.max(1, attempts);
		this.backoff = backoff;
		this.rateLimitMultiplier = Math.max(1, rateLimitMultiplier);
		this.sleeper = sleeper;
	}

	public <T> T execute(Supplier<T> call) {
		RuntimeException last = null;

		for (int attempt = 0; attempt < this.attempts; attempt++) {
			try {
				return call.get();
			}
			catch (BrokerException.SessionExpired | BrokerException.NotAllowListed
					| BrokerException.NotInstalled ex) {
				// A person has to act. Retrying wastes time and hides the real message.
				throw ex;
			}
			catch (CommandGuard.ForbiddenCommandException ex) {
				// A refused command is refused every time, by construction.
				throw ex;
			}
			catch (BrokerException.RateLimited ex) {
				last = ex;
				pause(rateLimitWait(attempt));
			}
			catch (BrokerException ex) {
				last = ex;
				pause(this.backoff);
			}
		}
		throw last == null ? new BrokerException("call failed with no recorded cause") : last;
	}

	/** Longer than an ordinary retry, and longer again with each refusal. */
	Duration rateLimitWait(int attempt) {
		return this.backoff.multipliedBy((long) this.rateLimitMultiplier * (attempt + 1));
	}

	private void pause(Duration duration) {
		try {
			this.sleeper.sleep(duration.toMillis());
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BrokerException("retry was interrupted", ex);
		}
	}

	/** Injected so tests do not actually wait. */
	@FunctionalInterface
	interface Sleeper {

		void sleep(long millis) throws InterruptedException;
	}
}
