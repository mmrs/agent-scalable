package capital.scalable.agent.schedule;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.service.RealertLadderService;
import capital.scalable.agent.TestGates;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.service.ExtremeTrackerService;
import capital.scalable.agent.engine.service.RealertGateService;
import capital.scalable.agent.engine.service.StatePrunerService;
import capital.scalable.agent.engine.service.VerdictEngineService;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.ingest.service.SnapshotIngestService;
import capital.scalable.agent.portfolio.model.StoredSnapshot;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.schedule.model.Announcement;
import capital.scalable.agent.schedule.service.AlertJournalService;
import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.schedule.repository.AlertStateDocumentRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateDocumentRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateDocumentRepository;
import capital.scalable.agent.schedule.repository.MongoAlertStateRepository;
import capital.scalable.agent.schedule.repository.MongoCycleStateRepository;
import capital.scalable.agent.schedule.repository.MongoExtremeStateRepository;
import capital.scalable.agent.schedule.service.MarketHoursService;
import capital.scalable.agent.schedule.service.MonitorCycleService;
import capital.scalable.agent.schedule.service.MonitorScheduleService;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A cycle that will skip must not read the broker first.
 *
 * <p>The snapshot is four broker reads and a Secure Enclave signature. Taken before the
 * market-hours check, it ran every minute of a closed weekend against a real account.
 *
 * <p>A locked screen during any of those minutes became a failure alarm on the user's phone,
 * because the enclave refuses to sign for a locked session. That alarm fired for real on the
 * Sunday evening of 2026-08-09.
 */
class ClosedHoursCostNoBrokerReadTest {
	private static final String DATABASE = "agent_closed_hours_test";

	private static MongoTestSupport.Handle mongo;

	private static AlertStateRepository alertState;

	private static CycleStateRepository cycleState;

	private static ExtremeStateRepository extremeState;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		alertState = new MongoAlertStateRepository(
				mongo.repository(AlertStateDocumentRepository.class));
		cycleState = new MongoCycleStateRepository(
				mongo.repository(CycleStateDocumentRepository.class));
		extremeState = new MongoExtremeStateRepository(
				mongo.repository(ExtremeStateDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.emptyDatabase();
	}


	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final AgentProperties PROPERTIES = new AgentProperties(
			new VerdictProperties(new BigDecimal("7.0"),
					new BigDecimal("-10.0"), null, TestGates.realert("0.7", "0.5", "1.5", "3.0")),
			new AgentProperties.MonitorProperties(Duration.ofMinutes(15)), AgentProperties.IngestProperties.every("0 * * * * *"),
			new AgentProperties.MarketHoursProperties("Europe/Berlin", LocalTime.of(7, 30),
					LocalTime.of(23, 0),
					List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
							DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)), null,
			new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")), List.of(new BigDecimal("3")), TestGates.RETRACE),
			new AgentProperties.ReportProperties("output", 2, 25, Duration.ofDays(365)),
			new AgentProperties.UsageProperties(Duration.ofDays(90)));

	/** Fails the test the moment anything asks the broker for a snapshot. */
	private static final class UntouchableIngest extends SnapshotIngestService {

		private UntouchableIngest() {
			super(null, null, null, null, null, null, null, null, "EUR", null);
		}

		@Override
		public StoredSnapshot ingest() {
			throw new AssertionError("the broker was read for a cycle that was going to skip");
		}
	}

	/** Never reached: the ingest above fails first. */
	private static final class UntouchablePortfolio extends PortfolioService {

		private UntouchablePortfolio() {
			super(null, null, null, null, null, "EUR");
		}

		@Override
		public Snapshot snapshot() {
			throw new AssertionError("the broker was read for a cycle that was going to skip");
		}
	}

	/** Fails the test if any delivery is attempted. */
	private static final class UntouchableDelivery extends AlertDeliveryService {

		private UntouchableDelivery() {
			super(null, null, null, "chat", "EUR", null);
		}

		@Override
		public Result deliver(List<Announcement> verdicts) {
			throw new AssertionError("a skipped cycle must not deliver");
		}
	}

	private static MonitorScheduleService scheduleAt(ZonedDateTime now) {
		MonitorCycleService cycle = new MonitorCycleService(new MarketHoursService(PROPERTIES), new VerdictEngineService(),
				new RealertGateService(new RealertLadderService()),
				new WatchBandService(new RealertLadderService()),
				new StatePrunerService(),
				new ExtremeTrackerService(),
				new AlertJournalService(alertState),
				cycleState, extremeState,
				LiveSettings.of(PROPERTIES), InstrumentSettings.of());
		Clock clock = Clock.fixed(now.toInstant(), BERLIN);
		// An untripped breaker, so this test still measures only the market-hours check.
		return new MonitorScheduleService(cycle, new UntouchableIngest(), new UntouchablePortfolio(), new UntouchableDelivery(),
				clock, new RateLimitBreakerService(Duration.ofMinutes(15), clock));
	}

	@Test
	@DisplayName("a Sunday tick reads nothing and says why it skipped")
	void sundayReadsNothing() {
		// 2026-08-09 22:44 Berlin — the minute the real alarm fired.
		MonitorCycleService.Outcome outcome = scheduleAt(
				ZonedDateTime.of(2026, 8, 9, 22, 44, 0, 0, BERLIN)).runOnce(false);

		assertThat(outcome.ran()).isFalse();
		assertThat(outcome.reason()).isNotBlank();
	}

	@Test
	@DisplayName("a weekday tick outside the window reads nothing either")
	void closedWeekdayReadsNothing() {
		MonitorCycleService.Outcome outcome = scheduleAt(
				ZonedDateTime.of(2026, 8, 10, 6, 0, 0, 0, BERLIN)).runOnce(false);

		assertThat(outcome.ran()).isFalse();
	}

	@Test
	@DisplayName("force still reads — it is the explicit exception, not a leak")
	void forceStillReads() {
		// The same schedule, forced: the snapshot must be attempted, which the untouchable
		// portfolio reports as its AssertionError. Catching it here proves the read happened
		// without wiring a whole fixture broker.
		assertThatThrownBy(() -> scheduleAt(
				ZonedDateTime.of(2026, 8, 9, 22, 44, 0, 0, BERLIN)).runOnce(true))
				.isInstanceOf(AssertionError.class)
				.hasMessageContaining("broker was read");
	}
}
