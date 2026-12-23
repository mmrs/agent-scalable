package capital.scalable.agent.schedule.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.model.PowerSource;

/**
 * Says once when the host loses main power, and once when it comes back.
 *
 * <p>The same shape as {@link MonitorHealthService} and for the same reason: the source is polled,
 * so announcing every observation would send one message per tick for as long as the cable is out.
 *
 * <p>The all-clear is conditional on the warning having gone out. A "restored" for a two-second
 * unplug nobody was told about is noise, and noise is what trains a reader to swipe past the
 * pair that matters.
 */
public class PowerHealthService {

	/** Read at each reading, so a changed delay applies to the outage in progress. */
	private final Supplier<Duration> alertAfter;

	private final Duration shutdownAfter;

	private Instant lostAt;

	private boolean warned;

	/** For a host with no shutdown rule of its own: the warning names no deadline. */
	public PowerHealthService(Duration alertAfter) {
		this(alertAfter, Duration.ZERO);
	}

	/**
	 * @param shutdownAfter the host's own grace period before it powers off, configured rather
	 *     than read from the rule that acts, and so kept in step by hand. Zero names none.
	 */
	public PowerHealthService(Duration alertAfter, Duration shutdownAfter) {
		this(() -> alertAfter, shutdownAfter);
	}

	private String owedAllClear;

	public PowerHealthService(Supplier<Duration> alertAfter, Duration shutdownAfter) {
		this.alertAfter = alertAfter;
		this.shutdownAfter = Objects.isNull(shutdownAfter) ? Duration.ZERO : shutdownAfter;
	}

	/**
	 * @return the message to send, or empty when there is nothing new to say
	 */
	public Optional<String> observe(PowerReading reading, Instant now) {
		if (reading.source() == PowerSource.UNKNOWN) {
			// Not a reading of "on main power": treating it as one would answer a warning already
			// sent with an all-clear that observed nothing.
			return Optional.empty();
		}
		if (reading.isOnMains()) {
			Optional<String> owed = Optional.ofNullable(this.owedAllClear);
			this.owedAllClear = null;
			return restored(now).or(() -> owed);
		}
		if (Objects.isNull(this.lostAt)) {
			this.lostAt = now;
		}
		Duration gone = Duration.between(this.lostAt, now);
		if (this.warned || gone.compareTo(this.alertAfter.get()) < 0) {
			return Optional.empty();
		}
		this.warned = true;
		return Optional.of(warning(reading, gone, this.shutdownAfter));
	}

	/**
	 * The warning just returned did not reach anyone: it is owed again at the next reading, and
	 * no all-clear follows one nobody saw.
	 */
	public void warningNotDelivered() {
		this.warned = false;
	}

	/** The all-clear just returned did not reach anyone: said again at the next reading on main power. */
	public void allClearNotDelivered(String text) {
		this.owedAllClear = text;
	}

	private Optional<String> restored(Instant now) {
		Instant lost = this.lostAt;
		boolean owed = this.warned;
		// Cleared either way, so a second outage is announced as its own rather than as a
		// continuation of one that has already ended.
		this.lostAt = null;
		this.warned = false;
		if (!owed) {
			return Optional.empty();
		}
		String forHowLong = Objects.isNull(lost) ? ""
				: " after " + humanise(Duration.between(lost, now)) + " on battery";
		return Optional.of("✅🔌 MAIN POWER RESTORED — the host is back on AC" + forHowLong
				+ ". Shutdown cancelled.");
	}

	private static String warning(PowerReading reading, Duration gone, Duration shutdownAfter) {
		return "⚠️🪫 ON BATTERY — the host lost main power " + humanise(gone) + " ago"
				+ charge(reading) + ".\n"
				+ deadline(gone, shutdownAfter) + " Plug in, or leave the lid open.";
	}

	/**
	 * Both halves, because either alone misleads: the rule is what a reader can check against the
	 * host, the remainder is what they can act on. Zero gets the condition and no figure at all.
	 */
	private static String deadline(Duration gone, Duration shutdownAfter) {
		if (shutdownAfter.isZero() || shutdownAfter.isNegative()) {
			return "It powers itself off if the lid is closed and main power has not come back "
					+ "(the ac-loss-shutdown unit).";
		}
		Duration left = shutdownAfter.minus(gone);
		String rule = "It powers itself off " + humanise(shutdownAfter)
				+ " after losing main power if the lid is closed";
		// alert-after above the host's own delay is a misconfiguration, and "in -3 minutes" is
		// how it would read.
		return left.isNegative() || left.isZero()
				? rule + " — that has already passed, so it goes down as soon as the lid closes."
				: rule + " — about " + humanise(left) + " from now.";
	}

	private static String charge(PowerReading reading) {
		return Objects.isNull(reading.battery()) ? "" : ", at " + reading.battery() + "%";
	}

	/** Whole minutes: the poll cannot resolve finer, and seconds would read as precision. */
	private static String humanise(Duration duration) {
		long minutes = duration.toMinutes();
		if (minutes < 1) {
			return "less than a minute";
		}
		return minutes == 1 ? "1 minute" : minutes + " minutes";
	}
}
