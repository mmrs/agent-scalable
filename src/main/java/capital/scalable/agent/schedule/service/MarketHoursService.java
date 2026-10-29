package capital.scalable.agent.schedule.service;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.Set;

import capital.scalable.agent.config.AgentProperties;

import org.springframework.stereotype.Service;

/**
 * Whether the monitor should run right now, and whether it missed anything.
 *
 * <p>The window is expressed in the exchange's own zone, carried explicitly in configuration
 * rather than taken from the host. A laptop that travels would otherwise silently change when the
 * agent believes the market is open.
 *
 * <p>Missed cycles are detected by comparing the last recorded run against now — never by asking
 * the operating system about sleep and wake. A suspended process cannot observe its own
 * suspension, and an OS-event approach would be platform-specific for no gain.
 */
@Service
public class MarketHoursService {

	/** Why a cycle is or is not running, so a skipped run is explicable rather than silent. */
	public record Decision(boolean shouldRun, String reason) {
	}

	private final ZoneId zone;

	private final LocalTime open;

	private final LocalTime close;

	private final Set<DayOfWeek> tradingDays;

	private final Duration interval;

	public MarketHoursService(AgentProperties properties) {
		AgentProperties.MarketHoursProperties hours = properties.marketHours();
		this.zone = ZoneId.of(hours.zone());
		this.open = hours.open();
		this.close = hours.close();
		this.tradingDays = Set.copyOf(hours.days());
		this.interval = properties.monitor().interval();
	}

	public Decision decide(Instant now) {
		ZonedDateTime local = now.atZone(this.zone);

		if (!this.tradingDays.contains(local.getDayOfWeek())) {
			return new Decision(false, "%s is not a trading day"
					.formatted(local.getDayOfWeek().name().substring(0, 3).toLowerCase()));
		}
		LocalTime time = local.toLocalTime();
		if (time.isBefore(this.open)) {
			return new Decision(false, "before the %s open".formatted(this.open));
		}
		// Inclusive of the closing minute: a window ending at 23:00 should still run at 23:00,
		// which is how the current system reads its own configuration.
		if (time.isAfter(this.close)) {
			return new Decision(false, "after the %s close".formatted(this.close));
		}
		return new Decision(true, "within market hours");
	}

	/**
	 * Whether the exchange trades at all on a given civil day, ignoring the time of day.
	 *
	 * <p>Separate from {@link #decide} because the question differs: that one asks whether a cycle
	 * should run now, this asks which day a price is compared against. Asking {@code decide} at an
	 * assumed hour would be right only while the configured window contained that hour.
	 *
	 * <p>Weekends and configured non-trading days only — the agent holds no holiday calendar, so a
	 * closed Thursday reads as a trading day with no observations rather than as a non-trading day.
	 * Callers must treat a missing row as "not comparable", which is what they do anyway.
	 */
	public boolean isTradingDay(LocalDate day) {
		return this.tradingDays.contains(day.getDayOfWeek());
	}

	/**
	 * The most recent trading day strictly before {@code from}, or empty if none lies within
	 * {@code lookBackDays}.
	 *
	 * <p>What an overnight gap is measured across. Bounded rather than unbounded so a
	 * misconfiguration naming no trading days terminates instead of walking backwards forever.
	 */
	public Optional<LocalDate> previousTradingDay(LocalDate from,
			int lookBackDays) {
		for (int back = 1; back <= lookBackDays; back++) {
			LocalDate candidate = from.minusDays(back);
			if (isTradingDay(candidate)) {
				return Optional.of(candidate);
			}
		}
		return Optional.empty();
	}

	/**
	 * The newest trading day whose session has ended by {@code now}: today once past the close,
	 * otherwise the trading day before. A window ending later than this has not closed yet.
	 */
	public Optional<LocalDate> lastClosedTradingDay(Instant now, int lookBackDays) {
		ZonedDateTime local = now.atZone(this.zone);
		LocalDate today = local.toLocalDate();
		if (isTradingDay(today) && local.toLocalTime().isAfter(this.close)) {
			return Optional.of(today);
		}
		return previousTradingDay(today, lookBackDays);
	}

	/**
	 * How many cycles were missed since the last recorded run.
	 *
	 * <p>Counts only intervals that fall inside market hours, so an overnight gap or a weekend is
	 * not reported as hundreds of missed cycles — those were never going to run.
	 *
	 * @param lastRun when a cycle last completed, or empty if none ever has
	 * @return the number of cycles that should have run and did not
	 */
	public long missedCycles(Optional<Instant> lastRun, Instant now) {
		if (lastRun.isEmpty()) {
			return 0;   // nothing was ever promised, so nothing was missed
		}
		Instant previous = lastRun.get();
		if (!previous.isBefore(now)) {
			// A future timestamp means a clock change, not a missed cycle.
			return 0;
		}

		long missed = 0;
		// Half an interval of slack on the comparison, not on the grid: the completion stamp
		// jitters by the snapshot's duration, so a strict cut-off read ordinary minutes as
		// "1 cycle(s) missed" whenever a cycle finished milliseconds later than the last.
		//
		// The points themselves stay put, so the market-hours window judges the same instants.
		Duration slack = this.interval.dividedBy(2);
		for (Instant point = previous.plus(this.interval);
				point.plus(slack).isBefore(now);
				point = point.plus(this.interval)) {
			if (decide(point).shouldRun()) {
				missed++;
			}
			if (missed > MISSED_CEILING) {
				// A very old timestamp should report "a lot", not spend minutes counting.
				return MISSED_CEILING;
			}
		}
		return missed;
	}

	/** Enough to say "something is wrong" without walking months of intervals. */
	static final long MISSED_CEILING = 10_000;
}
