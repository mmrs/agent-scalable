package capital.scalable.agent.reminders.service;

import capital.scalable.agent.config.ReminderProperties;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import capital.scalable.agent.TestGates;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderState;
import capital.scalable.agent.schedule.service.MarketHoursService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where an anchor points, and when that answer is allowed to change.
 *
 * <p>Two claims. A lead landing on a day nothing trades moves back rather than carrying stale
 * figures, and a reporting date that moves takes the due time with it.
 *
 * <p>The second is the reason the row stores an anchor at all.
 */
@DisplayName("a reminder's anchor is resolved, never stored")
class ReminderResolverServiceTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final ReminderProperties SETTINGS = new ReminderProperties(true, Duration.ofHours(8),
			"0 * * * * *", new ReminderProperties.Lead(1, LocalTime.of(8, 0)),
			new ReminderProperties.Lead(0, LocalTime.of(21, 0)));

	private static final String ISIN = "US6792951054";

	/** A Monday, deliberately: the case a calendar-day offset gets wrong. */
	private static final LocalDate MONDAY_REPORT = LocalDate.of(2026, 11, 30);

	private static MarketHoursService marketHours() {
		return new MarketHoursService(new AgentProperties(
				new VerdictProperties(new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
						TestGates.realert("0.7", "0.5", "1.5", "3.0")),
				new AgentProperties.MonitorProperties(Duration.ofMinutes(15)), AgentProperties.IngestProperties.every("0 * * * * *"),
				new AgentProperties.MarketHoursProperties("Europe/Berlin", LocalTime.of(7, 30),
						LocalTime.of(23, 0),
						List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
								DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)),
				null,
				new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")),
						List.of(new BigDecimal("3")), TestGates.RETRACE),
				new AgentProperties.ReportProperties("output",
						2, 25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90))));
	}

	private static EarningsCalendarRepository.Entry entry(LocalDate date) {
		return new EarningsCalendarRepository.Entry("OKTA", ISIN, "Okta Inc", date,
				new BigDecimal("0.9538"), null, Instant.parse("2026-08-27T06:00:00Z"));
	}

	private static ReminderEntity morningBefore() {
		return new ReminderEntity("r1", ISIN, "wanted to buy near the earnings date",
				AnchorKind.BEFORE_EARNINGS, null, 1, LocalTime.of(8, 0), null, 0, null, null,
				ReminderState.PENDING, Instant.parse("2026-08-27T06:00:00Z"), "test", null, null);
	}

	private static ReminderResolverService resolverSeeing(EarningsCalendarRepository calendar) {
		return new ReminderResolverService(calendar, marketHours(), SETTINGS, BERLIN,
				Clock.fixed(Instant.parse("2026-08-27T06:00:00Z"), ZoneOffset.UTC));
	}

	@Test
	@DisplayName("one day before a Monday report is the preceding Friday, not the Sunday")
	void anOffsetLandsOnATradingDay() {
		EarningsCalendarRepository calendar = Mockito.mock(EarningsCalendarRepository.class);
		Mockito.when(calendar.earliestAfter(Mockito.eq(ISIN), Mockito.any()))
				.thenReturn(Optional.of(entry(MONDAY_REPORT)));

		assertThat(resolverSeeing(calendar).resolve(morningBefore())).hasValueSatisfying(due -> {
			assertThat(due.event())
					.as("the event is the report, whatever day the card is sent on")
					.isEqualTo(MONDAY_REPORT);
			assertThat(due.dueAt().atZone(BERLIN).toLocalDate())
					.as("nothing has traded since Friday, so a Sunday card carries Friday's prices")
					.isEqualTo(LocalDate.of(2026, 11, 27));
			assertThat(due.dueAt().atZone(BERLIN).toLocalTime()).isEqualTo(LocalTime.of(8, 0));
		});
	}

	@Test
	@DisplayName("a reporting date that moves takes the due time with it, and rewrites nothing")
	void aMovedDateMovesTheDueTime() {
		EarningsCalendarRepository calendar = Mockito.mock(EarningsCalendarRepository.class);
		ReminderEntity reminder = morningBefore();

		Mockito.when(calendar.earliestAfter(Mockito.eq(ISIN), Mockito.any()))
				.thenReturn(Optional.of(entry(MONDAY_REPORT)));
		var before = resolverSeeing(calendar).resolve(reminder).orElseThrow();

		// The sweep withdraws and rewrites projections as they shift. Nothing touches the reminder.
		Mockito.when(calendar.earliestAfter(Mockito.eq(ISIN), Mockito.any()))
				.thenReturn(Optional.of(entry(LocalDate.of(2026, 12, 7))));
		var after = resolverSeeing(calendar).resolve(reminder).orElseThrow();

		assertThat(after.event()).isEqualTo(LocalDate.of(2026, 12, 7));
		assertThat(after.dueAt())
				.as("a stored timestamp would still point at November, and say nothing about it")
				.isNotEqualTo(before.dueAt());
		assertThat(after.dueAt().atZone(BERLIN).toLocalDate())
				.isEqualTo(LocalDate.of(2026, 12, 4));
	}

	@Test
	@DisplayName("an instrument with no forward date resolves to nothing, which is not never")
	void noForwardDateResolvesToNothing() {
		EarningsCalendarRepository calendar = Mockito.mock(EarningsCalendarRepository.class);
		Mockito.when(calendar.earliestAfter(Mockito.eq(ISIN), Mockito.any()))
				.thenReturn(Optional.empty());

		assertThat(resolverSeeing(calendar).resolve(morningBefore()))
				.as("a withdrawn projection must not be read as the name never reporting again")
				.isEmpty();
	}

	@Test
	@DisplayName("an instant anchor resolves to itself")
	void anInstantResolvesToItself() {
		Instant at = Instant.parse("2026-11-27T07:00:00Z");
		ReminderEntity reminder = new ReminderEntity("r2", ISIN, "look at it", AnchorKind.AT, at,
				null, null, 1, 0, null, null, ReminderState.PENDING,
				Instant.parse("2026-08-27T06:00:00Z"), "test", null, null);

		assertThat(resolverSeeing(Mockito.mock(EarningsCalendarRepository.class)).resolve(reminder))
				.hasValueSatisfying(due -> {
					assertThat(due.dueAt()).isEqualTo(at);
					assertThat(due.event()).isEqualTo(LocalDate.of(2026, 11, 27));
				});
	}

	/**
	 * The report's own day is still resolvable on that day.
	 *
	 * <p>A zero-day lead is owed at a time on the reporting date itself. Resolved with a strictly
	 * after-today query, that date vanished the moment it arrived and the reminder was never owed
	 * at all — silently, and again every quarter.
	 *
	 * <p>Stubbing the port hid it: this asserts the argument the port is asked with instead.
	 */
	@Test
	@DisplayName("a zero-day lead is still resolvable on the reporting date itself")
	void theReportsOwnDayIsNotExcluded() {
		EarningsCalendarRepository calendar = Mockito.mock(EarningsCalendarRepository.class);
		Mockito.when(calendar.earliestAfter(Mockito.eq(ISIN), Mockito.any()))
				.thenReturn(Optional.of(entry(MONDAY_REPORT)));

		ReminderEntity sameDay = new ReminderEntity("r3", ISIN, "on the day",
				AnchorKind.BEFORE_EARNINGS, null, 0, LocalTime.of(9, 0), null, 0, null, null,
				ReminderState.PENDING, Instant.parse("2026-08-27T06:00:00Z"), "test", null, null);

		// The clock is the reporting day itself, which is when this has to still resolve.
		ReminderResolverService onTheDay = new ReminderResolverService(calendar, marketHours(),
				SETTINGS, BERLIN, Clock.fixed(MONDAY_REPORT.atTime(7, 0).atZone(BERLIN).toInstant(),
						ZoneOffset.UTC));

		assertThat(onTheDay.resolve(sameDay)).hasValueSatisfying(due -> {
			assertThat(due.event()).isEqualTo(MONDAY_REPORT);
			assertThat(due.dueAt())
					.isEqualTo(MONDAY_REPORT.atTime(9, 0).atZone(BERLIN).toInstant());
		});

		ArgumentCaptor<LocalDate> asked = ArgumentCaptor.forClass(LocalDate.class);
		Mockito.verify(calendar).earliestAfter(Mockito.eq(ISIN), asked.capture());
		assertThat(asked.getValue())
				.as("asked as of the day itself, so the port must include that date")
				.isEqualTo(MONDAY_REPORT);
	}

	@Test
	@DisplayName("a report already sent or missed for is not named as the next one due")
	void aSettledReportIsPassedOver() {
		EarningsCalendarRepository calendar = Mockito.mock(EarningsCalendarRepository.class);
		LocalDate next = LocalDate.of(2027, 3, 1);
		Mockito.when(calendar.earliestAfter(ISIN, LocalDate.of(2026, 8, 27)))
				.thenReturn(Optional.of(entry(MONDAY_REPORT)));
		Mockito.when(calendar.earliestAfter(ISIN, MONDAY_REPORT.plusDays(1))).thenReturn(Optional.of(entry(next)));
		ReminderEntity missed = new ReminderEntity("r1", ISIN, "look", AnchorKind.BEFORE_EARNINGS, null, 1,
				LocalTime.of(8, 0), null, 0, null, MONDAY_REPORT, ReminderState.PENDING,
				Instant.parse("2026-08-27T06:00:00Z"), "test", null, null);

		assertThat(resolverSeeing(calendar).resolve(missed))
				.hasValueSatisfying(due -> assertThat(due.event()).isEqualTo(next));
	}
}
