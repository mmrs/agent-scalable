package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.TestGates;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.service.ExtremeTrackerService;
import capital.scalable.agent.engine.service.RealertGateService;
import capital.scalable.agent.engine.service.RealertLadderService;
import capital.scalable.agent.engine.service.StatePrunerService;
import capital.scalable.agent.engine.service.VerdictEngineService;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.schedule.service.AlertJournalService;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.schedule.repository.AlertStateDocumentRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateDocumentRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateDocumentRepository;
import capital.scalable.agent.schedule.repository.MongoAlertStateRepository;
import capital.scalable.agent.schedule.repository.MongoCycleStateRepository;
import capital.scalable.agent.schedule.repository.MongoExtremeStateRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Coverage reporting, written against the outage that motivated it.
 *
 * <p>The real gap: last cycle Wednesday 10:32, machine off until Saturday 22:03. Thursday and
 * Friday were trading days and nothing ran. The system said nothing, because the only thing that
 * counted missed cycles ran inside the monitor — and the monitor was not running.
 */
class MonitoringCoverageServiceTest {
	private static final String DATABASE = "agent_coverage_test";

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
			new VerdictProperties(
					new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
					TestGates.realert("0.7", "0.5", "1.5", "3.0")),
			new AgentProperties.MonitorProperties(Duration.ofMinutes(15)), AgentProperties.IngestProperties.every("0 * * * * *"),
			new AgentProperties.MarketHoursProperties("Europe/Berlin",
					LocalTime.of(7, 30), LocalTime.of(23, 0),
					List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
							DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)), null,
			new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")), List.of(new BigDecimal("3")), TestGates.RETRACE),
			new AgentProperties.ReportProperties("output", 2, 25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90)));

	private static Instant at(String local) {
		return LocalDateTime.parse(local).atZone(BERLIN).toInstant();
	}

	private static MonitoringCoverageService coverageWith(Optional<Instant> lastCompleted) {
		CycleStateRepository cycles = mock(CycleStateRepository.class);
		when(cycles.lastCompleted()).thenReturn(lastCompleted);
		when(cycles.count()).thenReturn(lastCompleted.isPresent() ? 1L : 0L);
		return new MonitoringCoverageService(cycles, new MarketHoursService(PROPERTIES));
	}

	@Nested
	@DisplayName("the outage this was written for")
	class TheRealOutage {

		@Test
		@DisplayName("a mid-week machine outage is reported as missed coverage")
		void midWeekOutageIsNotCurrent() {
			// Wednesday morning to Saturday night: exactly what happened.
			MonitoringCoverageService.Coverage coverage =
					coverageWith(Optional.of(at("2026-08-05T10:32:26"))).at(at("2026-08-08T22:03:51"));

			assertThat(coverage.current()).isFalse();
			assertThat(coverage.missedCycles()).isPositive();
			assertThat(coverage.summary()).contains("NOT current");
		}

		@Test
		@DisplayName("a weekend gap starts costing coverage the moment Monday opens")
		void coverageResumesAtTheOpen() {
			// 07:30 open, asked at 08:00: the half hour after the bell is real lost coverage even
			// though everything before it was a weekend.
			MonitoringCoverageService.Coverage coverage =
					coverageWith(Optional.of(at("2026-08-07T23:00:00"))).at(at("2026-08-10T08:00:00"));

			assertThat(coverage.current()).isFalse();
			assertThat(coverage.missedCycles()).isEqualTo(30);
		}

		@Test
		@DisplayName("the same gap length over a weekend costs no coverage")
		void weekendGapIsStillCurrent() {
			// Friday close to just before Monday's open is longer in wall-clock than a Thursday
			// outage and costs nothing, which is why coverage counts market hours, not elapsed time.
			MonitoringCoverageService.Coverage coverage =
					coverageWith(Optional.of(at("2026-08-07T23:00:00"))).at(at("2026-08-10T07:29:00"));

			assertThat(coverage.current()).isTrue();
			assertThat(coverage.missedCycles()).isZero();
		}
	}

	@Test
	@DisplayName("a weekend skip must not erase a weekday outage")
	void weekendSkipsDoNotEraseAnOutage() {
		// The exact sequence that happened: dark Wed 10:32 through Fri, machine back Sat 22:03.
		// Saturday cycles run and skip (market closed).
		//
		// If a skip records a completed cycle, the stored timestamp moves to Saturday and Thursday
		// and Friday vanish — the outage this whole class exists to report becomes invisible.
		CycleStateRepository cycles = cycleState;
		cycles.recordCompleted(at("2026-08-05T10:32:26"));
		MonitorCycleService cycle = new MonitorCycleService(new MarketHoursService(PROPERTIES),
				new VerdictEngineService(),
				new RealertGateService(new RealertLadderService()),
				new WatchBandService(new RealertLadderService()),
				new StatePrunerService(),
				new ExtremeTrackerService(),
				new AlertJournalService(alertState),
				cycles, extremeState,
				LiveSettings.of(PROPERTIES), InstrumentSettings.of());

		// Saturday evening: the machine is back, the market is shut, cycles tick and skip.
		cycle.run(at("2026-08-08T22:04:00"), List.of(), List.of(), v -> { }, m -> { }, false);
		cycle.run(at("2026-08-08T22:05:00"), List.of(), List.of(), v -> { }, m -> { }, false);

		MonitoringCoverageService.Coverage coverage =
				new MonitoringCoverageService(cycles, new MarketHoursService(PROPERTIES)).at(at("2026-08-08T22:06:00"));

		assertThat(coverage.current())
				.as("Thursday and Friday were lost; a weekend skip must not paper over them")
				.isFalse();
	}

	@Test
	@DisplayName("never having run is not reported as healthy")
	void neverRanIsNotCurrent() {
		// The failure mode that matters most: absence of evidence rendering as a clean bill.
		MonitoringCoverageService.Coverage coverage = coverageWith(Optional.empty()).at(at("2026-08-10T10:00:00"));

		assertThat(coverage.current()).isFalse();
		assertThat(coverage.everRan()).isFalse();
		assertThat(coverage.summary()).contains("has ever completed");
	}

	@Test
	@DisplayName("a cycle that just ran is current")
	void freshCycleIsCurrent() {
		MonitoringCoverageService.Coverage coverage =
				coverageWith(Optional.of(at("2026-08-10T10:00:00"))).at(at("2026-08-10T10:01:00"));

		assertThat(coverage.current()).isTrue();
		assertThat(coverage.summary()).contains("current");
	}

	@Test
	@DisplayName("a future timestamp is a clock change, not an outage")
	void futureTimestampIsNotAnOutage() {
		MonitoringCoverageService.Coverage coverage =
				coverageWith(Optional.of(at("2026-08-10T12:00:00"))).at(at("2026-08-10T10:00:00"));

		assertThat(coverage.current()).isTrue();
		assertThat(coverage.missedCycles()).isZero();
	}

	@Test
	@DisplayName("the summary always says how long ago, never only a boolean")
	void summaryCarriesTheElapsedTime() {
		// A bare false tells a user nothing actionable; "3d 11h" tells them what they lost.
		MonitoringCoverageService.Coverage coverage =
				coverageWith(Optional.of(at("2026-08-05T10:32:26"))).at(at("2026-08-08T22:03:51"));

		assertThat(coverage.summary()).containsPattern("\\d+d \\d+h");
	}

	@Test
	@DisplayName("price checks switched off are not called current, though no cycle was missed")
	void switchedOffIsNotCurrent() {
		CycleStateRepository cycles = mock(CycleStateRepository.class);
		when(cycles.lastCompleted()).thenReturn(Optional.of(at("2026-08-05T10:32:26")));
		MonitoringCoverageService.Coverage coverage = new MonitoringCoverageService(cycles,
				new MarketHoursService(new AgentProperties(PROPERTIES.verdict(), PROPERTIES.monitor(),
						AgentProperties.IngestProperties.every("-"), PROPERTIES.marketHours(), null, PROPERTIES.watch(),
						PROPERTIES.reports(), PROPERTIES.usage()))).at(at("2026-08-08T22:03:51"));

		assertThat(coverage.current()).isFalse();
		assertThat(coverage.summary()).contains("switched off");
	}
}
