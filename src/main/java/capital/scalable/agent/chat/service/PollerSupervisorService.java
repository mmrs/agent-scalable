package capital.scalable.agent.chat.service;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Keeps the chat poller's failures to itself.
 *
 * <p>Under the old design the Telegram bot was its own process, so a crash there could not touch the
 * monitor. Now everything shares one JVM, and an unhandled error in a poll loop could end the thread
 * that also runs scheduled cycles — a regression from consolidating the runtimes, not inherited.
 *
 * <p>So every cycle is contained: any throwable is caught, counted and reported, and the loop
 * backs off rather than dying. The one exception is interruption, which is a shutdown request and
 * is honoured immediately.
 *
 * <p>Backoff grows with consecutive failures so a persistent outage — Telegram down, no network —
 * stops hammering, and resets the moment a cycle succeeds.
 */
public class PollerSupervisorService {

	/** What the supervisor observed, for a health endpoint and the logs. */
	public record Health(long cycles, long failures, long consecutiveFailures, String lastError) {

		public boolean isHealthy() {
			return this.consecutiveFailures == 0;
		}
	}

	private final Duration baseBackoff;

	private final Duration maxBackoff;

	private final AtomicLong cycles = new AtomicLong();

	private final AtomicLong failures = new AtomicLong();

	private final AtomicLong consecutive = new AtomicLong();

	private final AtomicReference<String> lastError = new AtomicReference<>();

	/**
	 * The failure itself, not only its text.
	 *
	 * <p>Needed because some failures are not transient and the caller has to tell which: a
	 * Telegram 409 means another poller holds the token, and no amount of backing off will change
	 * that. Reconstructing it from the message would mean matching on prose.
	 */
	private final AtomicReference<Throwable> lastFailure = new AtomicReference<>();

	public PollerSupervisorService(Duration baseBackoff, Duration maxBackoff) {
		this.baseBackoff = baseBackoff;
		this.maxBackoff = maxBackoff;
	}

	/**
	 * Run one poll cycle, absorbing any failure.
	 *
	 * @return true when the cycle succeeded
	 * @throws InterruptedException only when the thread is interrupted, which means shutdown
	 */
	public boolean runOnce(PollCycle cycle) throws InterruptedException {
		try {
			cycle.run();
			this.cycles.incrementAndGet();
			this.consecutive.set(0);
			this.lastError.set(null);
			this.lastFailure.set(null);
			return true;
		}
		catch (InterruptedException ex) {
			// A shutdown request, not a failure. Restore the flag and let the caller stop.
			Thread.currentThread().interrupt();
			throw ex;
		}
		catch (Throwable ex) {
			// Throwable, not Exception: an Error here would otherwise kill the thread that also
			// serves MCP tools and scheduled cycles.
			this.failures.incrementAndGet();
			this.consecutive.incrementAndGet();
			this.lastError.set(ex.getClass().getSimpleName() + ": " + ex.getMessage());
			this.lastFailure.set(ex);
			return false;
		}
	}

	/** How long to wait before the next attempt, given how many have failed in a row. */
	public Duration backoff() {
		long consecutiveFailures = this.consecutive.get();
		if (consecutiveFailures == 0) {
			return Duration.ZERO;
		}
		// Doubling, capped — and the cap applies to the multiplier, not only to the result. Growing
		// the Duration first throws rather than saturating: at the configured 5s base the 62nd
		// consecutive failure exceeds what a Duration can hold.
		//
		// The poll loop catches only InterruptedException, so that killed the thread during exactly
		// the outage this backs off for — a 409 no retry can clear reaches 62 in a few hours.
		long ceiling = this.baseBackoff.isZero() ? 1L
				: Math.max(1L, this.maxBackoff.dividedBy(this.baseBackoff));
		long multiplier = Math.min(1L << Math.min(consecutiveFailures - 1, 62), ceiling);
		Duration grown = this.baseBackoff.multipliedBy(multiplier);
		return grown.compareTo(this.maxBackoff) > 0 ? this.maxBackoff : grown;
	}

	/** What the last failed cycle threw, or null after a success. */
	public Throwable lastFailure() {
		return this.lastFailure.get();
	}

	public Health health() {
		return new Health(this.cycles.get(), this.failures.get(), this.consecutive.get(),
				this.lastError.get());
	}

	/** One iteration of the poll loop. */
	@FunctionalInterface
	public interface PollCycle {

		void run() throws Exception;
	}
}
