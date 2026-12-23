package capital.scalable.agent.reminders.service;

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
import capital.scalable.agent.config.ReminderProperties;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderCard;
import capital.scalable.agent.reminders.model.ReminderState;
import capital.scalable.agent.reminders.repository.ReminderRepository;
import capital.scalable.agent.schedule.service.MarketHoursService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * When a reminder speaks, when it stays quiet, and when it admits it missed.
 *
 * <p>The claim that matters most is the middle one: a reminder owed while the agent was down is
 * delivered late and says so, or is recorded as missed and says nothing.
 *
 * <p>Never delivered as though it were timely.
 */
@DisplayName("reminders are owed, late, or missed — and never quietly late")
class ReminderEvaluationServiceTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final String ISIN = "US6792951054";

	/** A Monday report, so the morning-before lead lands on the Friday. */
	private static final LocalDate REPORT = LocalDate.of(2026, 11, 30);

	/** Friday 27.11.2026 at 08:00 Berlin — what the lead resolves to. */
	private static final Instant DUE = LocalDate.of(2026, 11, 27)
			.atTime(8, 0).atZone(BERLIN).toInstant();

	private static ReminderProperties settings() {
		return new ReminderProperties(true, Duration.ofHours(8),
				"0 * * * * *",
				new ReminderProperties.Lead(1, LocalTime.of(8, 0)),
				new ReminderProperties.Lead(0, LocalTime.of(21, 0)));
	}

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

	private static ReminderEntity reminder(Integer limit, int deliveries, LocalDate firedFor) {
		return new ReminderEntity("r1", ISIN, "wanted to buy near the earnings date",
				AnchorKind.BEFORE_EARNINGS, null, 1, LocalTime.of(8, 0), limit, deliveries,
				firedFor, null, ReminderState.PENDING, Instant.parse("2026-08-27T06:00:00Z"),
				"test", null, null);
	}

	/** A fixture wired at one instant, with the calendar holding one reporting date. */
	private record Fixture(ReminderEvaluationService evaluation, ReminderRepository reminders,
			ReminderDelivery delivery) {
	}

	private static Fixture at(Instant now, LocalDate reportDate, ReminderEntity... pending) {
		return alsoReported(now, reportDate, null, pending);
	}

	/**
	 * @param reportedOn a past date the instrument actually reported on, with an actual published
	 *     — which is what distinguishes last quarter's report from one that was postponed
	 */
	private static Fixture alsoReported(Instant now, LocalDate reportDate, LocalDate reportedOn,
			ReminderEntity... pending) {
		EarningsCalendarRepository calendar = Mockito.mock(EarningsCalendarRepository.class);
		Mockito.when(calendar.earliestAfter(Mockito.eq(ISIN), Mockito.any()))
				.thenReturn(java.util.Objects.isNull(reportDate) ? Optional.empty()
						: Optional.of(new EarningsCalendarRepository.Entry("OKTA", ISIN, "Okta",
								reportDate, new BigDecimal("0.95"), null, now)));
		Mockito.when(calendar.latestOnOrBefore(Mockito.eq(ISIN), Mockito.any()))
				.thenReturn(java.util.Objects.isNull(reportedOn) ? Optional.empty()
						: Optional.of(new EarningsCalendarRepository.Entry("OKTA", ISIN, "Okta",
								reportedOn, new BigDecimal("0.95"), new BigDecimal("1.05"), now)));

		ReminderRepository reminders = Mockito.mock(ReminderRepository.class);
		Mockito.when(reminders.pending()).thenReturn(List.of(pending));
		for (ReminderEntity each : pending) {
			Mockito.when(reminders.find(each.id())).thenReturn(Optional.of(each));
		}

		ReminderDelivery delivery = Mockito.mock(ReminderDelivery.class);
		Mockito.when(delivery.deliver(Mockito.any()))
				.thenReturn(ReminderDelivery.Outcome.DELIVERED);

		Clock clock = Clock.fixed(now, ZoneOffset.UTC);
		return new Fixture(new ReminderEvaluationService(reminders,
				new ReminderResolverService(calendar, marketHours(), settings(), BERLIN, clock),
				delivery, settings(), BERLIN, clock), reminders, delivery);
	}

	@Test
	@DisplayName("a reminder owed now is delivered and stamped against the event")
	void anOwedReminderIsDelivered() {
		Fixture fixture = at(DUE, REPORT, reminder(null, 0, null));

		assertThat(fixture.evaluation().evaluate().delivered()).isEqualTo(1);

		ArgumentCaptor<ReminderCard> card = ArgumentCaptor.forClass(ReminderCard.class);
		Mockito.verify(fixture.delivery()).deliver(card.capture());
		assertThat(card.getValue().event()).isEqualTo(REPORT);
		assertThat(card.getValue().late()).isFalse();
		assertThat(card.getValue().deliveryNumber()).isEqualTo(1);

		ArgumentCaptor<ReminderEntity> saved = ArgumentCaptor.forClass(ReminderEntity.class);
		Mockito.verify(fixture.reminders()).save(saved.capture());
		assertThat(saved.getValue().lastFiredFor()).isEqualTo(REPORT);
		assertThat(saved.getValue().deliveries()).isEqualTo(1);
		assertThat(saved.getValue().state()).isEqualTo(ReminderState.PENDING);
	}

	@Test
	@DisplayName("a reminder not yet owed says nothing")
	void anUnowedReminderIsQuiet() {
		Fixture fixture = at(DUE.minus(Duration.ofHours(2)), REPORT, reminder(null, 0, null));

		assertThat(fixture.evaluation().evaluate().delivered()).isZero();
		Mockito.verify(fixture.delivery(), Mockito.never()).deliver(Mockito.any());
	}

	@Test
	@DisplayName("a reminder owed while the agent was down is delivered late, and says so")
	void aLateReminderAdmitsIt() {
		Fixture fixture = at(DUE.plus(Duration.ofHours(3)), REPORT, reminder(null, 0, null));

		assertThat(fixture.evaluation().evaluate().delivered()).isEqualTo(1);

		ArgumentCaptor<ReminderCard> card = ArgumentCaptor.forClass(ReminderCard.class);
		Mockito.verify(fixture.delivery()).deliver(card.capture());
		assertThat(card.getValue().late())
				.as("a silently late card reads exactly like a timely one")
				.isTrue();
	}

	@Test
	@DisplayName("past the grace window nothing is sent, and the miss is recorded")
	void aMissedWindowIsRecordedNotSent() {
		Fixture fixture = at(DUE.plus(Duration.ofHours(9)), REPORT, reminder(null, 0, null));

		ReminderEvaluationService.Pass pass = fixture.evaluation().evaluate();
		assertThat(pass.missed()).isEqualTo(1);
		assertThat(pass.delivered()).isZero();
		Mockito.verify(fixture.delivery(), Mockito.never()).deliver(Mockito.any());

		ArgumentCaptor<ReminderEntity> saved = ArgumentCaptor.forClass(ReminderEntity.class);
		Mockito.verify(fixture.reminders()).save(saved.capture());
		assertThat(saved.getValue().lastMissedFor()).isEqualTo(REPORT);
		assertThat(saved.getValue().deliveries())
				.as("a miss is not a delivery and must not consume one")
				.isZero();
		assertThat(saved.getValue().state())
				.as("missing one report does not end a reminder with deliveries left")
				.isEqualTo(ReminderState.PENDING);
	}

	@Test
	@DisplayName("an event already spoken for is not spoken for twice")
	void oneEventYieldsOneCard() {
		Fixture fixture = at(DUE, REPORT, reminder(null, 1, REPORT));

		assertThat(fixture.evaluation().evaluate().delivered()).isZero();
		Mockito.verify(fixture.delivery(), Mockito.never()).deliver(Mockito.any());
	}

	@Test
	@DisplayName("the delivery that exhausts the limit knows it is the last, and spends the reminder")
	void theFinalDeliveryIsMarked() {
		Fixture fixture = at(DUE, REPORT, reminder(2, 1, LocalDate.of(2026, 8, 26)));

		assertThat(fixture.evaluation().evaluate().delivered()).isEqualTo(1);

		ArgumentCaptor<ReminderCard> card = ArgumentCaptor.forClass(ReminderCard.class);
		Mockito.verify(fixture.delivery()).deliver(card.capture());
		assertThat(card.getValue().finalDelivery())
				.as("a series that simply stops cannot be told from one that broke")
				.isTrue();

		ArgumentCaptor<ReminderEntity> saved = ArgumentCaptor.forClass(ReminderEntity.class);
		Mockito.verify(fixture.reminders()).save(saved.capture());
		assertThat(saved.getValue().state()).isEqualTo(ReminderState.SPENT);
	}

	@Test
	@DisplayName("a postponed report is named as moved; the next quarter's is not")
	void aMovedDateIsNamed() {
		// Spoken for 30.11. That day came and went with no report — the row was withdrawn and
		// rewritten to 07.12, so the calendar holds no actual for it.
		Fixture moved = alsoReported(
				LocalDate.of(2026, 12, 4).atTime(8, 0).atZone(BERLIN).toInstant(),
				LocalDate.of(2026, 12, 7), null, reminder(null, 1, REPORT));
		ArgumentCaptor<ReminderCard> card = ArgumentCaptor.forClass(ReminderCard.class);

		assertThat(moved.evaluation().evaluate().delivered()).isEqualTo(1);
		Mockito.verify(moved.delivery()).deliver(card.capture());
		assertThat(card.getValue().movedFrom())
				.as("without this a second card is indistinguishable from a duplicate")
				.isEqualTo(REPORT);

		// Same shape, one difference: 30.11 carries an actual, so the company reported that day
		// and 02.03 is simply the following quarter.
		Fixture nextQuarter = alsoReported(
				LocalDate.of(2027, 3, 1).atTime(8, 0).atZone(BERLIN).toInstant(),
				LocalDate.of(2027, 3, 2), REPORT, reminder(null, 1, REPORT));
		ArgumentCaptor<ReminderCard> later = ArgumentCaptor.forClass(ReminderCard.class);

		assertThat(nextQuarter.evaluation().evaluate().delivered()).isEqualTo(1);
		Mockito.verify(nextQuarter.delivery()).deliver(later.capture());
		assertThat(later.getValue().movedFrom())
				.as("last quarter's report happened; nothing moved")
				.isNull();
	}

	@Test
	@DisplayName("an anchor resolving to nothing leaves the reminder pending and silent")
	void anUnresolvableAnchorWaits() {
		Fixture fixture = at(DUE, null, reminder(null, 0, null));

		ReminderEvaluationService.Pass pass = fixture.evaluation().evaluate();
		assertThat(pass.delivered()).isZero();
		assertThat(pass.missed())
				.as("a withdrawn projection is not a missed reminder")
				.isZero();
		Mockito.verify(fixture.delivery(), Mockito.never()).deliver(Mockito.any());
		Mockito.verify(fixture.reminders(), Mockito.never()).save(Mockito.any());
	}

	@Test
	@DisplayName("a delivery that fails stamps nothing, so the next tick tries again")
	void aFailedDeliveryStampsNothing() {
		Fixture fixture = at(DUE, REPORT, reminder(null, 0, null));
		Mockito.when(fixture.delivery().deliver(Mockito.any()))
				.thenReturn(ReminderDelivery.Outcome.FAILED);

		assertThat(fixture.evaluation().evaluate().delivered()).isZero();
		Mockito.verify(fixture.reminders(), Mockito.never()).save(Mockito.any());
	}

	@Test
	@DisplayName("a suppressed channel stamps nothing either, and is not a failure")
	void aSuppressedDeliveryIsNotAFailure() {
		Fixture fixture = at(DUE, REPORT, reminder(null, 0, null));
		Mockito.when(fixture.delivery().deliver(Mockito.any()))
				.thenReturn(ReminderDelivery.Outcome.SUPPRESSED);

		ReminderEvaluationService.Pass pass = fixture.evaluation().evaluate();
		assertThat(pass.delivered()).isZero();
		assertThat(pass.missed())
				.as("a channel not carrying reminders is a decision, not a missed window")
				.isZero();
		Mockito.verify(fixture.reminders(), Mockito.never()).save(Mockito.any());
	}

	@Test
	@DisplayName("one reminder that throws does not take the rest of the pass with it")
	void oneBadReminderDoesNotAbortThePass() {
		ReminderEntity poison = reminder(null, 0, null);
		Fixture fixture = at(DUE, REPORT, poison);

		// Aborting the loop left every reminder after this one unserved, with nothing naming them.
		Mockito.when(fixture.delivery().deliver(Mockito.any()))
				.thenThrow(new IllegalStateException("boom"));

		assertThat(fixture.evaluation().evaluate())
				.as("the pass completes rather than propagating")
				.isEqualTo(new ReminderEvaluationService.Pass(0, 0));
	}

	@Test
	@DisplayName("a report-day reminder unsent at midnight is still sent late, then recorded as missed")
	void yesterdaysReportIsStillOwed() {
		ReminderEntity evening = new ReminderEntity("r1", ISIN, "on the day", AnchorKind.BEFORE_EARNINGS,
				null, 0, LocalTime.of(21, 0), null, 0, null, null, ReminderState.PENDING,
				Instant.parse("2026-08-27T06:00:00Z"), "test", null, null);
		LocalDate next = LocalDate.of(2027, 3, 2);
		Instant midnight = REPORT.plusDays(1).atStartOfDay(BERLIN).toInstant();

		Fixture late = alsoReported(midnight.plus(Duration.ofMinutes(10)), next, REPORT, evening);
		assertThat(late.evaluation().evaluate().delivered()).isEqualTo(1);

		for (int hours : new int[] { 7, 9, 60 }) {
			Fixture tooLate = alsoReported(midnight.plus(Duration.ofHours(hours)), next, REPORT, evening);
			assertThat(tooLate.evaluation().evaluate().missed()).as("%d h on", hours).isEqualTo(1);
		}
	}

	@Test
	@DisplayName("a reminder stopped while the pass was running is not sent")
	void aReminderStoppedMeanwhileIsNotSent() {
		Fixture fixture = at(DUE, REPORT, reminder(null, 0, null));
		Mockito.when(fixture.reminders().find("r1")).thenReturn(Optional.empty());

		assertThat(fixture.evaluation().evaluate().delivered()).isZero();
		Mockito.verify(fixture.delivery(), Mockito.never()).deliver(Mockito.any());
	}
}
