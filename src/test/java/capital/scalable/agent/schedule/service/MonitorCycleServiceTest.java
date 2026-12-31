package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.TestGates;
import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.ExtremeTrackerService;
import capital.scalable.agent.engine.service.RealertGateService;
import capital.scalable.agent.engine.service.RealertLadderService;
import capital.scalable.agent.engine.service.StatePrunerService;
import capital.scalable.agent.engine.service.VerdictEngineService;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.schedule.exception.StoreUnavailableException;
import capital.scalable.agent.schedule.model.Announcement;
import capital.scalable.agent.schedule.service.AlertJournalService;
import capital.scalable.agent.schedule.repository.AlertStateDocumentRepository;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateDocumentRepository;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateDocumentRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;
import capital.scalable.agent.schedule.repository.MongoAlertStateRepository;
import capital.scalable.agent.schedule.repository.MongoCycleStateRepository;
import capital.scalable.agent.schedule.repository.MongoExtremeStateRepository;

import com.mongodb.MongoWriteConcernException;
import com.mongodb.ServerAddress;
import com.mongodb.bulk.WriteConcernError;
import org.bson.BsonDocument;

import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.UncategorizedMongoDbException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The cycle is where every safety property has to hold together rather than individually.
 */
class MonitorCycleServiceTest {

	private static final String DATABASE = "agent_monitor_cycle_test";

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

	private static final VerdictProperties THRESHOLDS = new VerdictProperties(
			new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
			TestGates.realert("0.7", "0.5", "1.5", "3.0"));

	private static final AgentProperties PROPERTIES = new AgentProperties(
			THRESHOLDS,
			new AgentProperties.MonitorProperties(Duration.ofMinutes(15)), AgentProperties.IngestProperties.every("0 * * * * *"),
			new AgentProperties.MarketHoursProperties("Europe/Berlin",
					LocalTime.of(7, 30), LocalTime.of(23, 0),
					List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
							DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)), null,
			new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")), List.of(new BigDecimal("3")), TestGates.RETRACE),
				new AgentProperties.ReportProperties("output", 2, 25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90)));

	private static Instant berlin(String when) {
		return LocalDateTime.parse(when).atZone(BERLIN).toInstant();
	}

	private static Holding holding(String price) {
		return new Holding("US0378331005", "Apple", "AAPL", new BigDecimal("10"),
				new BigDecimal(price), new BigDecimal("100"), "EUR");
	}

	private record Fixture(MonitorCycleService cycle, List<Verdict> delivered,
			CycleStateRepository cycles, AlertStateRepository alerts) {
	}

	private static Fixture fixture() {
		return fixture(PROPERTIES);
	}

	private static Fixture fixture(AgentProperties properties) {
		return fixture(properties, extremeState);
	}

	private static Fixture fixture(AgentProperties properties,
			ExtremeStateRepository extremeState) {
		return fixture(properties, extremeState,
				InstrumentSettings.of());
	}

	private static Fixture fixture(AgentProperties properties,
			ExtremeStateRepository extremeState,
			InstrumentSettings instruments) {
		AlertStateRepository alerts = alertState;
		CycleStateRepository cycles = cycleState;
		List<Verdict> delivered = new ArrayList<>();
		MonitorCycleService cycle = new MonitorCycleService(new MarketHoursService(properties), new VerdictEngineService(),
				new RealertGateService(new RealertLadderService()), new WatchBandService(new RealertLadderService()),
				new StatePrunerService(),
				new ExtremeTrackerService(),
				new AlertJournalService(alerts), cycles, extremeState, LiveSettings.of(properties), instruments);
		return new Fixture(cycle, delivered, cycles, alerts);
	}

	/** The cycle with one instrument's stored settings in force. */
	private static Fixture fixtureWith(AgentProperties.InstrumentProperties instrument) {
		return fixture(PROPERTIES, extremeState, InstrumentSettings.of(instrument));
	}

	@Test
	@DisplayName("a weekend cycle is skipped and says why")
	void weekendSkips() {
		Fixture f = fixture();

		MonitorCycleService.Outcome outcome = f.cycle().run(berlin("2026-08-08T10:00:00"),
				List.of(holding("120")), List.of(), list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves -> { }, false);

		assertThat(outcome.ran()).isFalse();
		assertThat(outcome.reason()).contains("sat");
		assertThat(f.delivered()).isEmpty();
	}

	@Test
	@DisplayName("a skipped cycle is NOT recorded — it monitored nothing")
	void skippedCycleIsNotRecorded() {
		// Recording a skip would be a way to keep a closed weekend from reading as thousands of
		// missed cycles, and it is not needed: missedCycles counts market-hour intervals only, so
		// a weekend contributes zero either way.
		//
		// It is also harmful. A recorded skip moves the timestamp coverage measures from, so the
		// first weekend after a weekday outage would erase it.
		Fixture f = fixture();
		f.cycle().run(berlin("2026-08-08T10:00:00"), List.of(), List.of(), list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves -> { }, false);

		assertThat(f.cycles().lastCompleted()).isEmpty();
	}

	@Test
	@DisplayName("and a weekend still reports no missed cycles without that crutch")
	void weekendAloneReportsNothingMissed() {
		// The guarantee the deleted recording was standing in for, asserted directly.
		// From the Friday close exactly: an earlier start would count the remaining minutes of
		// Friday's session, which really would be missed coverage.
		Fixture f = fixture();
		f.cycles().recordCompleted(berlin("2026-08-07T23:00:00"));

		MonitorCycleService.Outcome outcome = f.cycle().run(berlin("2026-08-09T12:00:00"),
				List.of(), List.of(), list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves -> { }, false);

		assertThat(outcome.missed()).isZero();
	}

	@Test
	@DisplayName("the first run seeds silently rather than announcing every open position")
	void firstRunSeeds() {
		Fixture f = fixture();

		MonitorCycleService.Outcome outcome = f.cycle().run(berlin("2026-08-07T10:00:00"),
				List.of(holding("120")), List.of(), list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves -> { }, false);

		assertThat(outcome.ran()).isTrue();
		assertThat(outcome.evaluated()).isEqualTo(1);
		assertThat(outcome.alerted()).isZero();
		assertThat(f.delivered()).isEmpty();
	}

	@Test
	@DisplayName("a qualifying move on a later cycle is delivered once")
	void laterMoveAlertsOnce() {
		Fixture f = fixture();
		f.cycle().run(berlin("2026-08-07T10:00:00"), List.of(holding("120")),
				List.of(), list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves -> { }, false);
		f.cycle().run(berlin("2026-08-07T10:01:00"), List.of(holding("125")),
				List.of(), list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves -> { }, false);

		assertThat(f.delivered()).hasSize(1);

		// An unchanged price on the next cycle must not repeat it.
		f.cycle().run(berlin("2026-08-07T10:02:00"), List.of(holding("125")),
				List.of(), list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves -> { }, false);
		assertThat(f.delivered()).hasSize(1);
	}

	@Test
	@DisplayName("force runs outside market hours, and says it was forced")
	void forceOverridesHours() {
		Fixture f = fixture();

		MonitorCycleService.Outcome outcome = f.cycle().run(berlin("2026-08-08T10:00:00"),
				List.of(holding("120")), List.of(), list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves -> { }, true);

		assertThat(outcome.ran()).isTrue();
		assertThat(outcome.reason()).isEqualTo("forced");
	}

	@Test
	@DisplayName("nothing is delivered when the state cannot be saved")
	void storeFailureDeliversNothing() {
		// The cycle must fail loudly rather than announce something it cannot remember saying.
		// A mock, not the container: a database that is up cannot be told to fail on cue.
		AlertStateRepository failing = mock(AlertStateRepository.class);
		when(failing.load()).thenReturn(AlertState.of(Map.of(
				new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("5.0"))));
		doThrow(new IllegalStateException("connection refused")).when(failing).save(any());
		List<Verdict> delivered = new ArrayList<>();
		MonitorCycleService cycle = new MonitorCycleService(new MarketHoursService(PROPERTIES), new VerdictEngineService(),
				new RealertGateService(new RealertLadderService()), new WatchBandService(new RealertLadderService()),
				new StatePrunerService(),
				new ExtremeTrackerService(),
				new AlertJournalService(failing), cycleState,
				extremeState, LiveSettings.of(PROPERTIES),
				InstrumentSettings.of());

		assertThatExceptionOfType(StoreUnavailableException.class).isThrownBy(() ->
				cycle.run(berlin("2026-08-07T10:00:00"), List.of(holding("120")),
						List.of(), list -> delivered.addAll(list.stream().map(Announcement::verdict).toList()),
						moves -> { }, false));

		assertThat(delivered).isEmpty();
	}

	@Test
	@DisplayName("a watchlist move is not sent when its new anchor cannot be stored")
	void storeFailureDeliversNoMove() {
		AlertStateRepository failing = mock(AlertStateRepository.class);
		when(failing.load()).thenReturn(AlertState.of(Map.of(
				new AlertKey("CA82509L1076", AlertKey.Kind.WATCHANCHOR), new BigDecimal("100"))));
		doThrow(new IllegalStateException("connection refused")).when(failing).save(any());
		List<WatchBandService.Move> sent = new ArrayList<>();
		AgentProperties properties = new AgentProperties(THRESHOLDS, PROPERTIES.monitor(), PROPERTIES.ingest(),
				PROPERTIES.marketHours(), null, new AgentProperties.WatchProperties(true,
						List.of(new BigDecimal("5")), List.of(new BigDecimal("3")), TestGates.RETRACE),
				PROPERTIES.reports(), PROPERTIES.usage());
		MonitorCycleService cycle = new MonitorCycleService(new MarketHoursService(properties), new VerdictEngineService(),
				new RealertGateService(new RealertLadderService()), new WatchBandService(new RealertLadderService()),
				new StatePrunerService(), new ExtremeTrackerService(), new AlertJournalService(failing), cycleState,
				extremeState, LiveSettings.of(properties), InstrumentSettings.of());

		assertThatExceptionOfType(StoreUnavailableException.class).isThrownBy(() ->
				cycle.run(berlin("2026-08-07T10:00:00"), List.of(), List.of(watched("120")), list -> { },
						sent::addAll, false));

		assertThat(sent).isEmpty();
	}

	@Test
	@DisplayName("a receipt the replica set never confirms still leaves the cycle complete")
	void unconfirmedReceiptCompletesTheCycle() {
		// The primary applied the write; only the majority acknowledgement ran out of time. This is
		// the last thing a cycle does, so throwing here would report an outage over work already
		// delivered.
		CycleStateRepository unconfirmed = mock(CycleStateRepository.class);
		doThrow(replicationTimedOut()).when(unconfirmed).recordCompleted(any());
		List<Verdict> delivered = new ArrayList<>();
		MonitorCycleService cycle = cycleRecordingWith(unconfirmed);

		// The first cycle only seeds the alert state; the second is the one with something to say.
		cycle.run(berlin("2026-08-07T10:00:00"), List.of(holding("120")), List.of(),
				list -> delivered.addAll(list.stream().map(Announcement::verdict).toList()),
				moves -> { }, false);
		MonitorCycleService.Outcome outcome = cycle.run(berlin("2026-08-07T10:01:00"),
				List.of(holding("125")), List.of(),
				list -> delivered.addAll(list.stream().map(Announcement::verdict).toList()),
				moves -> { }, false);

		assertThat(outcome.ran()).isTrue();
		assertThat(delivered).hasSize(1);
	}

	@Test
	@DisplayName("an unreachable store at the receipt still leaves the cycle complete")
	void receiptFailureDoesNotUndoDeliveredWork() {
		// Not only the unconfirmed write. The receipt is stamped after the alerts have gone out, so
		// any failure here would report an outage over work the user has already received.
		CycleStateRepository failing = mock(CycleStateRepository.class);
		doThrow(new DataAccessResourceFailureException("connection refused"))
				.when(failing).recordCompleted(any());
		List<Verdict> delivered = new ArrayList<>();
		MonitorCycleService cycle = cycleRecordingWith(failing);

		cycle.run(berlin("2026-08-07T10:00:00"), List.of(holding("120")), List.of(),
				list -> delivered.addAll(list.stream().map(Announcement::verdict).toList()),
				moves -> { }, false);
		MonitorCycleService.Outcome outcome = cycle.run(berlin("2026-08-07T10:01:00"),
				List.of(holding("125")), List.of(),
				list -> delivered.addAll(list.stream().map(Announcement::verdict).toList()),
				moves -> { }, false);

		assertThat(outcome.ran()).isTrue();
		assertThat(delivered).hasSize(1);
	}

	/** The cycle with one particular receipt store, every other collaborator real. */
	private static MonitorCycleService cycleRecordingWith(CycleStateRepository cycles) {
		return new MonitorCycleService(new MarketHoursService(PROPERTIES), new VerdictEngineService(),
				new RealertGateService(new RealertLadderService()), new WatchBandService(new RealertLadderService()),
				new StatePrunerService(),
				new ExtremeTrackerService(),
				new AlertJournalService(alertState), cycles,
				extremeState, LiveSettings.of(PROPERTIES),
				InstrumentSettings.of());
	}

	/** What a shared Atlas cluster throws when majority acknowledgement runs out of time. */
	private static UncategorizedMongoDbException replicationTimedOut() {
		return new UncategorizedMongoDbException("waiting for replication timed out",
				new MongoWriteConcernException(
						new WriteConcernError(64, "WriteConcernFailed",
								"waiting for replication timed out", new BsonDocument()),
						null, new ServerAddress(), List.of()));
	}

	@Test
	@DisplayName("a gap since the last cycle is reported")
	void reportsMissedCycles() {
		Fixture f = fixture();
		f.cycles().recordCompleted(berlin("2026-08-07T10:00:00"));

		MonitorCycleService.Outcome outcome = f.cycle().run(berlin("2026-08-07T10:10:00"),
				List.of(holding("120")), List.of(), list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves -> { }, false);

		assertThat(outcome.missed()).isEqualTo(9);
	}

	/** The same properties with watching switched off. */
	private static Fixture fixtureWithWatching(boolean enabled) {
		return fixtureWithWatch(new AgentProperties.WatchProperties(enabled,
				List.of(new BigDecimal("5")), List.of(new BigDecimal("3")), TestGates.RETRACE));
	}

	private static Fixture fixtureWithWatch(AgentProperties.WatchProperties watch) {
		AgentProperties properties = new AgentProperties(THRESHOLDS, PROPERTIES.monitor(), PROPERTIES.ingest(),
				PROPERTIES.marketHours(), null, watch,
				PROPERTIES.reports(), PROPERTIES.usage());
		AlertStateRepository alerts = alertState;
		CycleStateRepository cycles = cycleState;
		MonitorCycleService cycle = new MonitorCycleService(new MarketHoursService(properties), new VerdictEngineService(),
				new RealertGateService(new RealertLadderService()), new WatchBandService(new RealertLadderService()),
				new StatePrunerService(),
				new ExtremeTrackerService(),
				new AlertJournalService(alerts), cycles, extremeState,
				LiveSettings.of(properties), InstrumentSettings.of());
		return new Fixture(cycle, new ArrayList<>(), cycles, alerts);
	}

	private static WatchItem watched(String price) {
		return new WatchItem("CA82509L1076", "Shopify", "SHOP",
				new BigDecimal(price), "EUR", false);
	}

	@Test
	@DisplayName("watching off means no watchlist move is ever announced")
	void watchingCanBeSwitchedOff() {
		// agent.watch.enabled was bound and never read: turning watching off changed nothing and
		// said nothing, while the Python engine gates the whole watchlist on it.
		Fixture off = fixtureWithWatching(false);
		List<WatchBandService.Move> moves = new ArrayList<>();

		off.cycle().run(berlin("2026-08-10T10:00:00"), List.of(), List.of(watched("100")),
				list -> off.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves::addAll, false);
		off.cycle().run(berlin("2026-08-10T10:01:00"), List.of(), List.of(watched("200")),
				list -> off.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves::addAll, false);

		assertThat(moves).isEmpty();
	}

	@Test
	@DisplayName("watching on announces the same move")
	void watchingOnStillWorks() {
		// The control: without it, the test above would pass on a cycle that never watches at all.
		Fixture on = fixtureWithWatching(true);
		List<WatchBandService.Move> moves = new ArrayList<>();

		on.cycle().run(berlin("2026-08-10T10:00:00"), List.of(), List.of(watched("100")),
				list -> on.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves::addAll, false);
		on.cycle().run(berlin("2026-08-10T10:01:00"), List.of(), List.of(watched("200")),
				list -> on.delivered().addAll(list.stream().map(Announcement::verdict).toList()), moves::addAll, false);

		assertThat(moves).isNotEmpty();
	}

	@Test
	@DisplayName("switching watching off leaves streaks where they were")
	void watchingOffKeepsStreaks() {
		// Two rungs up (5% then 2%), so a wiped streak is observable as a widened gate.
		AgentProperties.WatchProperties laddered = new AgentProperties.WatchProperties(true,
				List.of(new BigDecimal("5"), new BigDecimal("2")),
				List.of(new BigDecimal("3")), TestGates.RETRACE);
		Fixture on = fixtureWithWatch(laddered);
		List<WatchBandService.Move> moves = new ArrayList<>();

		// Seed, then fire once: the streak is up, length one.
		on.cycle().run(berlin("2026-08-10T10:00:00"), List.of(), List.of(watched("100")),
				list -> { }, moves::addAll, false);
		on.cycle().run(berlin("2026-08-10T10:01:00"), List.of(), List.of(watched("106")),
				list -> { }, moves::addAll, false);
		assertThat(moves).hasSize(1);

		// A cycle with watching off: not "every name muted", so the streak must survive it.
		fixtureWithWatching(false).cycle().run(berlin("2026-08-10T10:02:00"), List.of(),
				List.of(watched("106")), list -> { }, moves::addAll, false);

		// +2.8% clears only the streak's second rung — with the run wiped it needs 5% again.
		on.cycle().run(berlin("2026-08-10T10:03:00"), List.of(), List.of(watched("109")),
				list -> { }, moves::addAll, false);
		assertThat(moves).as("the off cycle neither alerted nor reset").hasSize(2);
	}

	@Test
	@DisplayName("a second alert carries the reading the first one made")
	void announcementCarriesThePreviousReading() {
		// The alert says "+14.0% ← +11.0%", and the second half of that only exists if the reading
		// from the last alert travels with the verdict. It was computed and dropped: delivery was
		// handed bare verdicts, so every live alert rendered as a first alert forever.
		Fixture f = fixture();
		List<Announcement> announced = new ArrayList<>();

		f.cycle().run(berlin("2026-08-10T10:00:00"), List.of(holding("110")), List.of(),
				announced::addAll, moves -> { }, false);
		f.cycle().run(berlin("2026-08-10T10:01:00"), List.of(holding("130")), List.of(),
				announced::addAll, moves -> { }, false);

		// The first cycle seeds silently against fresh state, so the announcement comes from the
		// second — and it must carry the reading the seed recorded, which is exactly the value the
		// "← +11.0%" half of the message prints.
		assertThat(announced).hasSize(1);
		assertThat(announced.get(0).previousPercent())
				.as("the reading from the previous cycle must travel with the verdict")
				.isNotNull();
	}

	@Test
	@DisplayName("a high survives a restart — the next process still knows the record")
	void extremesSurviveARestart() {
		// They lived in a field before, so every restart was a quiet amnesia: "highest since
		// tracking began" restarted at that day's price and the 🔺 flag decorated non-records.
		ExtremeStateRepository store = extremeState;

		Fixture first = fixture(PROPERTIES, store);
		first.cycle().run(berlin("2026-08-10T10:00:00"), List.of(holding("150")), List.of(),
				list -> { }, moves -> { }, false);

		assertThat(store.load())
				.as("the record set by the first process must be persisted")
				.containsKey("US0378331005");
		assertThat(store.load().get("US0378331005").high()).isEqualByComparingTo("150");

		// A new cycle instance — a restart — sharing only the store.
		Fixture second = fixture(PROPERTIES, store);
		second.cycle().run(berlin("2026-08-10T10:05:00"), List.of(holding("140")), List.of(),
				list -> { }, moves -> { }, false);

		assertThat(store.load().get("US0378331005").high())
				.as("a lower price after restart must not overwrite the surviving high")
				.isEqualByComparingTo("150");
	}

	@Test
	@DisplayName("a cycle with no holdings but a watchlist keeps every holding's high and low")
	void emptyHoldingsKeepTheRecords() {
		// 05.11.2026: one read returned the watchlist without the holdings, the watchlist kept
		// the shared live set non-empty, and every holding's record was wiped and re-seeded.
		Fixture f = fixture(PROPERTIES, extremeState);
		f.cycle().run(berlin("2026-08-10T10:00:00"), List.of(holding("150")),
				List.of(watched("100")), list -> { }, moves -> { }, false);

		f.cycle().run(berlin("2026-08-10T10:01:00"), List.of(), List.of(watched("100")),
				list -> { }, moves -> { }, false);

		assertThat(extremeState.load())
				.as("an empty holdings read is a blip, not a liquidation")
				.containsKey("US0378331005");
		assertThat(extremeState.load().get("US0378331005").high()).isEqualByComparingTo("150");
	}

	@Test
	@DisplayName("a muted holding never alerts through the scheduled cycle")
	void mutedHoldingNeverAlerts() {
		// The snapshot path applied the mute and the cycle did not, so `portfolio_status`
		// showed a holding as muted while the monitor kept alerting it at the global line —
		// the exact inversion of "a muted rule must never read as a rule that did not trigger".
		Fixture f = fixtureWith(new AgentProperties.InstrumentProperties(
				"US0378331005", "Apple", null, true, "muted in test", null, null, null));

		f.cycle().run(berlin("2026-08-10T10:00:00"), List.of(holding("110")), List.of(),
				list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()),
				moves -> { }, false);
		f.cycle().run(berlin("2026-08-10T10:01:00"), List.of(holding("130")), List.of(),
				list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()),
				moves -> { }, false);

		assertThat(f.delivered())
				.as("a +30%% reading on a muted holding must not reach delivery")
				.isEmpty();
	}

	@Test
	@DisplayName("a per-instrument threshold override governs the scheduled cycle")
	void perInstrumentThresholdGovernsTheCycle() {
		Fixture f = fixtureWith(new AgentProperties.InstrumentProperties(
				"US0378331005", "Apple", null, null, null, new BigDecimal("40.0"), null, null));

		f.cycle().run(berlin("2026-08-10T10:00:00"), List.of(holding("110")), List.of(),
				list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()),
				moves -> { }, false);
		f.cycle().run(berlin("2026-08-10T10:01:00"), List.of(holding("130")), List.of(),
				list -> f.delivered().addAll(list.stream().map(Announcement::verdict).toList()),
				moves -> { }, false);

		// +30% clears the global 7% line but not the instrument's own 40% line.
		assertThat(f.delivered())
				.as("the instrument's own sell line, not the global one, decides the alert")
				.isEmpty();
	}
}
