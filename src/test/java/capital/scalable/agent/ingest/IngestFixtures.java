package capital.scalable.agent.ingest;

import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import static org.mockito.Mockito.mock;
import java.time.Duration;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;
import java.time.Clock;
import java.util.Objects;
import java.util.function.Supplier;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.NormaliserService;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.service.VerdictEngineService;
import capital.scalable.agent.health.service.StoredSessionModeService;
import capital.scalable.agent.ingest.repository.IngestStateRepository;
import capital.scalable.agent.ingest.repository.SessionStateRepository;
import capital.scalable.agent.ingest.service.IngestStateService;
import capital.scalable.agent.ingest.service.SessionIngestService;
import capital.scalable.agent.ingest.service.SnapshotIngestService;
import capital.scalable.agent.portfolio.repository.PortfolioSnapshotRepository;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.portfolio.service.SnapshotStoreService;

/**
 * The ingest and its readers wired over a real database and an offline broker, so a test can read
 * the fixtures in once and then exercise what reads the store.
 */
public final class IngestFixtures implements AutoCloseable {

	private final MongoTestSupport.Handle mongo;

	private final ScClient client;

	private final Clock clock;

	public final IngestStateService state;

	public final SessionIngestService session;

	public final SnapshotStoreService store;

	public final SnapshotIngestService snapshot;

	public final StoredSessionModeService modes;

	/** Holds no trade unless a test says so. */
	public final TradeHistoryRepository trades = mock(TradeHistoryRepository.class);

	public IngestFixtures(String database, ScClient client, Clock clock) {
		this.mongo = MongoTestSupport.connectTo(database);
		this.client = client;
		this.clock = clock;
		this.state = new IngestStateService(this.mongo.repository(IngestStateRepository.class), clock, event -> { });
		SessionStateRepository sessions = this.mongo.repository(SessionStateRepository.class);
		this.session = new SessionIngestService(client, new SessionModeDetectorService(), sessions, this.state,
				clock);
		this.store = new SnapshotStoreService(this.mongo.repository(PortfolioSnapshotRepository.class));
		this.modes = new StoredSessionModeService(sessions);
		this.snapshot = new SnapshotIngestService(client, new NormaliserService(), InstrumentSettings.of(),
				this.store, this.state, this.session,
				new RateLimitBreakerService(Duration.ofMinutes(15), clock), this.trades, "EUR", clock);
	}

	public PortfolioService portfolio(AgentProperties properties) {
		Supplier<AgentProperties> supplier = () -> properties;
		return new PortfolioService(this.store, this.modes, new VerdictEngineService(), supplier,
				InstrumentSettings.of(), "EUR");
	}

	public ScClient client() {
		return this.client;
	}

	public Clock clock() {
		return this.clock;
	}

	public void reset() {
		this.mongo.emptyDatabase();
	}

	@Override
	public void close() {
		if (Objects.nonNull(this.mongo)) {
			this.mongo.close();
		}
	}
}
