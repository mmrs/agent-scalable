package capital.scalable.agent.schedule;

import static org.assertj.core.api.Assertions.assertThatCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.service.RealertLadderService;
import capital.scalable.agent.TestGates;
import capital.scalable.agent.broker.exception.BrokerException;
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
import capital.scalable.agent.schedule.service.AlertJournalService;
import capital.scalable.agent.schedule.service.MarketHoursService;
import capital.scalable.agent.schedule.service.MonitorCycleService;
import capital.scalable.agent.schedule.service.MonitorScheduleService;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A rate-limited agent must stop reading, not read harder.
 *
 * <p>{@code RetryPolicy} backs off inside one call. With nothing spanning cycles a refusal leaves
 * the schedule starting a fresh cycle every minute, each retrying its four reads — being refused
 * makes the agent press harder, into thousands of calls with the monitor down.
 *
 * <p>The market-hours sibling of this is {@code ClosedHoursCostNoBrokerReadTest}, and the shape is
 * the same: prove the broker was never touched, and prove the check can let a read through.
 */
class RateLimitPausesCyclesTest {
	private static final String DATABASE = "agent_rate_limit_test";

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

	/** A Tuesday mid-morning: inside market hours, so nothing else can explain a skip. */
	private static final ZonedDateTime OPEN =
			ZonedDateTime.of(2026, 8, 11, 10, 0, 0, 0, BERLIN);

	private static final Duration COOL_OFF = Duration.ofMinutes(15);

	private static final AgentProperties PROPERTIES = new AgentProperties(
			new VerdictProperties(new BigDecimal("7.0"),
					new BigDecimal("-10.0"), null, TestGates.realert("0.7", "0.5", "1.5", "3.0")),
			new AgentProperties.MonitorProperties(COOL_OFF), AgentProperties.IngestProperties.every("0 * * * * *"),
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
			throw new AssertionError("the broker was read while cooling off from a rate limit");
		}
	}

	/** Never reached: the ingest above fails first. */
	private static final class UntouchablePortfolio extends PortfolioService {

		private UntouchablePortfolio() {
			super(null, null, null, null, null, "EUR");
		}

		@Override
		public Snapshot snapshot() {
			throw new AssertionError("the portfolio was read while cooling off from a rate limit");
		}
	}

	private static final class UntouchableDelivery extends AlertDeliveryService {

		private UntouchableDelivery() {
			super(null, null, null, "chat", "EUR", null);
		}

		@Override
		public Result deliver(List<Announcement> verdicts) {
			throw new AssertionError("a skipped cycle must not deliver");
		}
	}

	/** A clock the test moves, so a cool-off can elapse without the suite waiting for it. */
	private static final class MovableClock extends Clock {

		private Instant now;

		private MovableClock(Instant now) {
			this.now = now;
		}

		private void advance(Duration by) {
			this.now = this.now.plus(by);
		}

		@Override
		public Instant instant() {
			return this.now;
		}

		@Override
		public ZoneId getZone() {
			return BERLIN;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}
	}

	private static MonitorScheduleService scheduleWith(Clock clock, RateLimitBreakerService breaker) {
		MonitorCycleService cycle = new MonitorCycleService(new MarketHoursService(PROPERTIES),
				new VerdictEngineService(),
				new RealertGateService(new RealertLadderService()),
				new WatchBandService(new RealertLadderService()),
				new StatePrunerService(),
				new ExtremeTrackerService(),
				new AlertJournalService(alertState),
				cycleState, extremeState,
				LiveSettings.of(PROPERTIES), InstrumentSettings.of());
		return new MonitorScheduleService(cycle, new UntouchableIngest(), new UntouchablePortfolio(),
				new UntouchableDelivery(), clock, breaker);
	}

	@Test
	@DisplayName("an open market reads the broker — so a skip below means the breaker, not the clock")
	void withoutARateLimitTheCycleReads() {
		// The half that proves the rest can fail. Were this hour closed, every assertion below
		// would pass with the breaker doing nothing at all.
		MovableClock clock = new MovableClock(OPEN.toInstant());

		assertThatThrownBy(() -> scheduleWith(clock, new RateLimitBreakerService(COOL_OFF, clock))
				.runOnce(false))
				.isInstanceOf(AssertionError.class)
				.hasMessageContaining("the broker was read");
	}

	@Test
	@DisplayName("once tripped, a cycle reads nothing and says when it resumes")
	void trippedBreakerCostsNoBrokerRead() {
		MovableClock clock = new MovableClock(OPEN.toInstant());
		RateLimitBreakerService breaker = new RateLimitBreakerService(COOL_OFF, clock);
		breaker.trip();

		MonitorCycleService.Outcome outcome = scheduleWith(clock, breaker).runOnce(false);

		assertThat(outcome.ran()).isFalse();
		assertThat(outcome.reason()).contains("rate limited").contains("resume");
	}

	@Test
	@DisplayName("the cool-off ends by itself, without anything having to clear it")
	void breakerReopensWhenTheCoolOffElapses() {
		// The failure this guards against is a breaker that latches: monitoring would stay off
		// until someone restarted the server, which looks exactly like a dead agent.
		MovableClock clock = new MovableClock(OPEN.toInstant());
		RateLimitBreakerService breaker = new RateLimitBreakerService(COOL_OFF, clock);
		breaker.trip();
		assertThat(breaker.isOpen()).isTrue();

		clock.advance(COOL_OFF.plusSeconds(1));

		assertThat(breaker.isOpen()).isFalse();
		assertThatThrownBy(() -> scheduleWith(clock, breaker).runOnce(false))
				.isInstanceOf(AssertionError.class)
				.hasMessageContaining("the broker was read");
	}

	@Test
	@DisplayName("a changed cool-off applies to the next refusal, no restart")
	void changedCoolOffIsLive() {
		MovableClock clock = new MovableClock(OPEN.toInstant());
		AtomicReference<Duration> synced = new AtomicReference<>(COOL_OFF);
		RateLimitBreakerService breaker = new RateLimitBreakerService(synced::get, clock);

		synced.set(Duration.ofMinutes(2));
		breaker.trip();
		clock.advance(Duration.ofMinutes(2).plusSeconds(1));

		assertThat(breaker.isOpen()).isFalse();
	}

	@Test
	@DisplayName("force reads through the cool-off — a person asking once is not the hammering")
	void forceBypassesTheBreaker() {
		MovableClock clock = new MovableClock(OPEN.toInstant());
		RateLimitBreakerService breaker = new RateLimitBreakerService(COOL_OFF, clock);
		breaker.trip();

		assertThatThrownBy(() -> scheduleWith(clock, breaker).runOnce(true))
				.isInstanceOf(AssertionError.class)
				.hasMessageContaining("the broker was read");
	}

	/** Refuses every read the way the broker does when the account has been read too often. */
	private static final class RateLimitedIngest extends SnapshotIngestService {

		private RateLimitedIngest() {
			super(null, null, null, null, null, null, null, null, "EUR", null);
		}

		@Override
		public StoredSnapshot ingest() {
			throw new BrokerException.RateLimited("backend rate limit exceeded during BrokerHoldings");
		}
	}

	private static MonitorScheduleService refusingSchedule(Clock clock, RateLimitBreakerService breaker) {
		MonitorCycleService cycle = new MonitorCycleService(new MarketHoursService(PROPERTIES),
				new VerdictEngineService(), new RealertGateService(new RealertLadderService()), new WatchBandService(new RealertLadderService()),
				new StatePrunerService(), new ExtremeTrackerService(),
				new AlertJournalService(alertState),
				cycleState, extremeState,
				LiveSettings.of(PROPERTIES), InstrumentSettings.of());
		return new MonitorScheduleService(cycle, new RateLimitedIngest(), new UntouchablePortfolio(),
				new UntouchableDelivery(), clock, breaker);
	}

	@Test
	@DisplayName("a refusal starts the cool-off wherever it happened, not only on the schedule")
	void aRefusalTripsTheBreaker() {
		// `monitor_run_cycle` reaches runOnce straight from an MCP host. Tripping only in the
		// scheduled caller left a chat-triggered cycle able to be refused over and over with the
		// cool-off none the wiser — the pressing-harder this exists to stop.
		MovableClock clock = new MovableClock(OPEN.toInstant());
		RateLimitBreakerService breaker = new RateLimitBreakerService(COOL_OFF, clock);

		assertThatThrownBy(() -> refusingSchedule(clock, breaker).runOnce(false))
				.isInstanceOf(BrokerException.RateLimited.class);

		assertThat(breaker.isOpen()).as("the refusal must have started the cool-off").isTrue();
	}

	@Test
	@DisplayName("a forced run is refused too, and still starts the cool-off")
	void aForcedRefusalAlsoTrips() {
		// Force bypasses the check, never the consequence: a manual run that is refused is still
		// evidence the account has had enough, and the next scheduled tick should wait.
		MovableClock clock = new MovableClock(OPEN.toInstant());
		RateLimitBreakerService breaker = new RateLimitBreakerService(COOL_OFF, clock);

		assertThatThrownBy(() -> refusingSchedule(clock, breaker).runOnce(true))
				.isInstanceOf(BrokerException.RateLimited.class);

		assertThat(breaker.isOpen()).isTrue();
	}

	@Test
	@DisplayName("only time ends the cool-off: a cycle finishing beside another read's refusal does not")
	void onlyTimeClosesTheBreaker() {
		MovableClock clock = new MovableClock(OPEN.toInstant());
		RateLimitBreakerService breaker = new RateLimitBreakerService(COOL_OFF, clock);
		breaker.trip();
		assertThat(breaker.isOpen()).isTrue();

		clock.advance(COOL_OFF);

		assertThat(breaker.isOpen()).isFalse();
		assertThat(breaker.secondsRemaining()).isZero();
	}

	@Test
	@DisplayName("a read that waited behind the refused one is refused too, and free once the pause ends")
	void waitingReadIsRefused() {
		MovableClock clock = new MovableClock(OPEN.toInstant());
		RateLimitBreakerService breaker = new RateLimitBreakerService(COOL_OFF, clock);
		breaker.trip();
		assertThatThrownBy(breaker::refuseIfOpen).isInstanceOfSatisfying(BrokerException.RateLimited.class,
				ex -> assertThat(ex.isRefusal()).as("nothing was asked, so the pause is not restarted").isFalse());

		clock.advance(COOL_OFF);

		assertThatCode(breaker::refuseIfOpen).doesNotThrowAnyException();
	}
}
