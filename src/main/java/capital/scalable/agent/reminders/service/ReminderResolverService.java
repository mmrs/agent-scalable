package capital.scalable.agent.reminders.service;

import capital.scalable.agent.config.ReminderProperties;
import java.util.function.Supplier;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.ResolvedDue;
import capital.scalable.agent.schedule.service.MarketHoursService;

import org.springframework.stereotype.Service;

/**
 * Where a reminder's anchor points, asked afresh every time.
 *
 * <p>Pure with respect to the reminder: resolving never writes to it. That is the whole reason a
 * reporting date can move without anything having to notice — the row holds an instrument, and the
 * date is looked up.
 */
@Service
public class ReminderResolverService {

	/**
	 * How far back the offset may search for a trading day per step.
	 *
	 * <p>A long weekend and a holiday either side of it. Not a tunable — it is the arithmetic's own
	 * bound, the same one {@code PriceWindowService} uses to find the day before this one.
	 */
	private static final int TRADING_DAY_LOOKBACK = 10;

	private final EarningsCalendarRepository calendar;

	private final MarketHoursService hours;

	/** Read at each use, so a changed grace applies to the next pass. */
	private final Supplier<ReminderProperties> settings;

	private final ZoneId localZone;

	private final Clock clock;

	public ReminderResolverService(EarningsCalendarRepository calendar, MarketHoursService hours,
			Supplier<ReminderProperties> settings, ZoneId localZone, Clock clock) {
		this.calendar = calendar;
		this.hours = hours;
		this.settings = settings;
		this.localZone = localZone;
		this.clock = clock;
	}

	/**
	 * The event this reminder is currently owed against, or empty when it cannot be said.
	 *
	 * <p>Empty is never "never": a sweep withdraws projections as they shift, and an unfollowed
	 * name stops being swept at all. A caller waits rather than concluding anything.
	 */
	public Optional<ResolvedDue> resolve(ReminderEntity reminder) {
		return switch (reminder.anchor()) {
			case AT -> at(reminder);
			case BEFORE_EARNINGS -> beforeEarnings(reminder);
		};
	}

	private Optional<ResolvedDue> at(ReminderEntity reminder) {
		if (Objects.isNull(reminder.at())) {
			return Optional.empty();
		}
		return Optional.of(new ResolvedDue(
				reminder.at().atZone(this.localZone).toLocalDate(), reminder.at()));
	}

	private Optional<ResolvedDue> beforeEarnings(ReminderEntity reminder) {
		if (Objects.isNull(reminder.isin())) {
			return Optional.empty();
		}
		LocalDate today = LocalDate.ofInstant(this.clock.instant(), this.localZone);
		return stillOwed(reminder, today).or(() -> this.calendar.earliestAfter(reminder.isin(), today)
				// Sent or missed already: the one it is owed for is the next, if the calendar holds it.
				.flatMap(entry -> reminder.hasSettled(entry.date())
						? this.calendar.earliestAfter(reminder.isin(), entry.date().plusDays(1))
						: Optional.of(entry))
				.flatMap(entry -> due(entry.date(), reminder)));
	}

	/** The last report, when nothing was sent or recorded for it or for one after: owed late, or a miss. */
	private Optional<ResolvedDue> stillOwed(ReminderEntity reminder, LocalDate today) {
		return this.calendar.latestOnOrBefore(reminder.isin(), today.minusDays(1))
				.filter(entry -> isBefore(reminder.lastFiredFor(), entry.date())
						&& isBefore(reminder.lastMissedFor(), entry.date()))
				.flatMap(entry -> due(entry.date(), reminder))
				.filter(due -> Objects.nonNull(reminder.createdAt())
						&& reminder.createdAt().isBefore(due.dueAt()));
	}

	private static boolean isBefore(LocalDate settled, LocalDate report) {
		return Objects.isNull(settled) || settled.isBefore(report);
	}

	private Optional<ResolvedDue> due(LocalDate report, ReminderEntity reminder) {
		return owedAt(report, reminder).map(due -> new ResolvedDue(report, due));
	}

	/** Whether it is too late to send this one at all. */
	public boolean lapsed(ResolvedDue due) {
		return this.clock.instant().isAfter(due.dueAt().plus(this.settings.get().grace()));
	}

	/**
	 * Whether the calendar still holds this report date, as opposed to it having been withdrawn.
	 *
	 * <p>What separates a postponed report from the following quarter's. Both leave a reminder
	 * having spoken for a date it is no longer pointed at, and both dates are in the past by the
	 * time the next card is owed, so "has it passed?" cannot tell them apart.
	 *
	 * <p>Answerable because the sweep deletes an unconfirmed date when it is rewritten, so a date with
	 * no row was withdrawn. One without an actual may have happened: some listings never get one.
	 */
	public boolean stillDatedOn(String isin, LocalDate date) {
		return this.calendar.latestOnOrBefore(isin, date)
				.filter(entry -> entry.date().equals(date))
				.isPresent();
	}

	/**
	 * The offset walked back in trading days, then placed at its civil time.
	 *
	 * <p>Trading days rather than calendar days because the card is made of market figures. One day
	 * before a Monday report is the Sunday, on which nothing has traded since Friday — so the card
	 * would carry Friday's prices while reading as though it described the state of play.
	 */
	private Optional<java.time.Instant> owedAt(LocalDate report, ReminderEntity reminder) {
		LocalDate day = report;
		int steps = Objects.isNull(reminder.offsetDays()) ? 0 : reminder.offsetDays();
		for (int back = 0; back < steps; back++) {
			// Absorbed with orElse, a lead that found no trading day quietly became the report's
			// own day — a reminder arriving on the wrong day and nothing saying so.
			Optional<LocalDate> earlier = this.hours.previousTradingDay(day, TRADING_DAY_LOOKBACK);
			if (earlier.isEmpty()) {
				return Optional.empty();
			}
			day = earlier.get();
		}
		return Optional.of(day.atTime(reminder.offsetTime()).atZone(this.localZone).toInstant());
	}
}
