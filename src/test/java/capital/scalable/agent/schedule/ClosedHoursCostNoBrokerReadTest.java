package capital.scalable.agent.schedule;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.service.AlertDelivery;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.service.ExtremeTracker;
import capital.scalable.agent.engine.service.RealertGate;
import capital.scalable.agent.engine.service.StatePruner;
import capital.scalable.agent.engine.service.VerdictEngine;
import capital.scalable.agent.engine.service.WatchBand;
import capital.scalable.agent.portfolio.PortfolioService;
import capital.scalable.agent.schedule.model.Announcement;
import capital.scalable.agent.schedule.repository.AlertJournal;
import capital.scalable.agent.schedule.repository.InMemoryRepositories;
import capital.scalable.agent.schedule.service.MarketHours;
import capital.scalable.agent.schedule.service.MonitorCycle;
import capital.scalable.agent.schedule.service.MonitorSchedule;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A cycle that will skip must not read the broker first.
 *
 * <p>The snapshot is four broker reads and a Secure Enclave signature. Taken before the
 * market-hours check, it ran every minute of a closed weekend against a real account — and a
 * locked screen during any of those minutes became a failure alarm on the user's phone, because
 * the enclave refuses to sign for a locked session. That alarm fired for real on 2026-08-09,
 * a Sunday evening.
 */
class ClosedHoursCostNoBrokerReadTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final AgentProperties PROPERTIES = new AgentProperties(
			new VerdictProperties(new BigDecimal("7.0"),
					new BigDecimal("-10.0"), null, new BigDecimal("0.7"), new BigDecimal("0.5"),
					new BigDecimal("1.5"), new BigDecimal("3.0")),
			new AgentProperties.MonitorProperties(Duration.ofMinutes(1), Duration.ofDays(90)),
			new AgentProperties.MarketHoursProperties("Europe/Berlin", LocalTime.of(7, 30),
					LocalTime.of(23, 0),
					List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
							DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)),
			new AgentProperties.WatchProperties(true, new BigDecimal("5"), new BigDecimal("3")),
			new AgentProperties.ReportProperties("output", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", 2, false),
			new AgentProperties.UsageProperties(Duration.ofDays(90)));

	/** Fails the test the moment anything asks it for a snapshot. */
	private static final class UntouchablePortfolio extends PortfolioService {

		private UntouchablePortfolio() {
			super(null, null, null, null, null, null, "EUR");
		}

		@Override
		public Snapshot snapshot() {
			throw new AssertionError("the broker was read for a cycle that was going to skip");
		}
	}

	/** Fails the test if any delivery is attempted. */
	private static final class UntouchableDelivery extends AlertDelivery {

		private UntouchableDelivery() {
			super(null, null, null, "chat", "EUR", null);
		}

		@Override
		public Result deliver(List<Announcement> verdicts) {
			throw new AssertionError("a skipped cycle must not deliver");
		}
	}

	private static MonitorSchedule scheduleAt(ZonedDateTime now) {
		MonitorCycle cycle = new MonitorCycle(new MarketHours(PROPERTIES), new VerdictEngine(),
				new RealertGate(),
				new WatchBand(),
				new StatePruner(),
				new ExtremeTracker(),
				new AlertJournal(InMemoryRepositories.alertState()),
				InMemoryRepositories.cycleState(), InMemoryRepositories.extremeState(),
				PROPERTIES, InstrumentSettings.of());
		return new MonitorSchedule(cycle, new UntouchablePortfolio(), new UntouchableDelivery(),
				Clock.fixed(now.toInstant(), BERLIN));
	}

	@Test
	@DisplayName("a Sunday tick reads nothing and says why it skipped")
	void sundayReadsNothing() {
		// 2026-08-09 22:44 Berlin — the minute the real alarm fired.
		MonitorCycle.Outcome outcome = scheduleAt(
				ZonedDateTime.of(2026, 8, 9, 22, 44, 0, 0, BERLIN)).runOnce(false);

		assertThat(outcome.ran()).isFalse();
		assertThat(outcome.reason()).isNotBlank();
	}

	@Test
	@DisplayName("a weekday tick outside the window reads nothing either")
	void closedWeekdayReadsNothing() {
		MonitorCycle.Outcome outcome = scheduleAt(
				ZonedDateTime.of(2026, 8, 10, 6, 0, 0, 0, BERLIN)).runOnce(false);

		assertThat(outcome.ran()).isFalse();
	}

	@Test
	@DisplayName("force still reads — it is the explicit exception, not a leak")
	void forceStillReads() {
		// The same schedule, forced: the snapshot must be attempted, which the untouchable
		// portfolio reports as its AssertionError. Catching it here proves the read happened
		// without wiring a whole fixture broker.
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> scheduleAt(
				ZonedDateTime.of(2026, 8, 9, 22, 44, 0, 0, BERLIN)).runOnce(true))
				.isInstanceOf(AssertionError.class)
				.hasMessageContaining("broker was read");
	}
}
