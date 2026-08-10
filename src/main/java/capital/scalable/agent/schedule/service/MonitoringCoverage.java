package capital.scalable.agent.schedule.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import capital.scalable.agent.schedule.repository.CycleStateRepository;

/**
 * Whether monitoring is actually current, answerable without running a cycle.
 *
 * <p>This exists because of a real outage. The monitor last completed a cycle on a Wednesday
 * morning; the machine was then off until Saturday night. Two trading days passed with no
 * monitoring at all, and nothing anywhere said so — the last-run timestamp was written on every
 * cycle and never once read back. A portfolio status would have answered cheerfully while resting
 * on prices three days stale.
 *
 * <p>The gap it closes is narrow but important. {@link MonitorCycle} already counts missed cycles,
 * but only <em>while running</em> — so the one condition worth reporting, the monitor not running,
 * is the one condition that reports nothing. Coverage is computed from the stored timestamp
 * instead, so it is answerable when the monitor is dead, which is exactly when it matters.
 *
 * <p>Silence is not evidence of calm. A monitor that cannot say whether it is running is
 * indistinguishable from one that is running and finding nothing.
 */
public class MonitoringCoverage {

	/**
	 * @param current whether every cycle that should have run, did
	 * @param missedCycles counted in market hours only, so a weekend is not reported as an outage
	 * @param summary a sentence fit to show a user, never merely a boolean
	 */
	public record Coverage(
			boolean current,
			boolean everRan,
			Optional<Instant> lastCycle,
			long missedCycles,
			String summary) {
	}

	private final CycleStateRepository cycles;

	private final MarketHours marketHours;

	public MonitoringCoverage(CycleStateRepository cycles, MarketHours marketHours) {
		this.cycles = cycles;
		this.marketHours = marketHours;
	}

	public Coverage at(Instant now) {
		Optional<Instant> last = this.cycles.lastCompleted();

		if (last.isEmpty()) {
			// Deliberately not "current". No cycle has ever completed, so there is no evidence of
			// coverage — and absence of evidence must not render as a clean bill of health.
			return new Coverage(false, false, Optional.empty(), 0,
					"No monitoring cycle has ever completed.");
		}

		long missed = this.marketHours.missedCycles(last, now);
		Duration since = Duration.between(last.get(), now);

		if (missed == 0) {
			return new Coverage(true, true, last, 0,
					"Monitoring is current; last cycle %s ago.".formatted(describe(since)));
		}

		// Stated in market hours rather than wall-clock: a Friday-evening to Monday-morning gap is
		// long but costs no coverage, while a Thursday outage of the same length costs two days.
		// A capped count is a floor, never an exact figure — saying "10000 missed" when the true
		// number is higher states something the engine did not compute.
		String atLeast = missed >= MarketHours.MISSED_CEILING ? "at least " : "";
		return new Coverage(false, true, last, missed,
				"Monitoring is NOT current: %s%d cycle(s) missed during market hours; last cycle %s ago."
						.formatted(atLeast, missed, describe(since)));
	}

	private static String describe(Duration since) {
		long days = since.toDays();
		if (days > 0) {
			return "%dd %dh".formatted(days, since.toHoursPart());
		}
		long hours = since.toHours();
		return hours > 0 ? "%dh %dm".formatted(hours, since.toMinutesPart())
				: "%dm".formatted(since.toMinutes());
	}
}
