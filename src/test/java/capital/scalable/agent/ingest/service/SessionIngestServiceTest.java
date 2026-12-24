package capital.scalable.agent.ingest.service;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.SessionModeDetectorService.Status;
import capital.scalable.agent.health.service.StoredSessionModeService;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.ingest.repository.IngestStateRepository;
import capital.scalable.agent.ingest.repository.SessionStateRepository;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the session mode is stored with its check time; a refused read stores its reason at once")
class SessionIngestServiceTest {

	private static final String DATABASE = "agent_session_ingest_test";

	private static final Instant T0 = Instant.parse("2026-12-19T10:00:00Z");

	private static MongoTestSupport.Handle mongo;

	private static SessionStateRepository sessions;

	private static IngestStateRepository states;

	private static final ScClient CLIENT = ScClient.offline(new CommandGuard(List.of(), List.of("whoami")),
			Path.of("tests", "fixtures").toAbsolutePath().normalize());

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		sessions = mongo.repository(SessionStateRepository.class);
		states = mongo.repository(IngestStateRepository.class);
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void empty() {
		mongo.emptyDatabase();
	}

	/** Answers whatever it is told to, so the test decides what the check found. */
	private static final class Answering extends SessionModeDetectorService {

		private Status next;

		@Override
		public Status detect(ScClient client) {
			return this.next;
		}
	}

	private static SessionIngestService ingest(Answering detector, Instant now) {
		Clock clock = Clock.fixed(now, ZoneOffset.UTC);
		return new SessionIngestService(CLIENT, detector, sessions, new IngestStateService(states, clock, event -> { }), clock);
	}

	private static StoredSessionModeService reader() {
		return new StoredSessionModeService(sessions);
	}

	@Test
	@DisplayName("nothing checked reads as UNKNOWN, never READ-ONLY")
	void noCheckNoClaim() {
		assertThat(reader().current()).isEmpty();
		assertThat(reader().mode()).isEqualTo(SessionMode.UNKNOWN);
	}

	@Test
	@DisplayName("a scheduled check stores the mode with the time it was checked")
	void scheduledCheck() {
		Answering detector = new Answering();
		detector.next = new Status(SessionMode.READ_ONLY, "me", "declared");

		ingest(detector, T0).ingest();

		StoredSessionModeService.Checked stored = reader().current().orElseThrow();
		assertThat(stored.mode()).isEqualTo(SessionMode.READ_ONLY);
		assertThat(stored.checkedAt()).isEqualTo(T0);
		assertThat(states.findById(IngestDataset.SESSION).orElseThrow().lastSuccess()).isEqualTo(T0);
	}

	@Test
	@DisplayName("a check that could not answer keeps the stored mode and records the failure")
	void indeterminateKeepsMode() {
		Answering detector = new Answering();
		detector.next = new Status(SessionMode.READ_ONLY, "me", "declared");
		ingest(detector, T0).ingest();

		detector.next = new Status(SessionMode.UNKNOWN, null, SessionModeDetectorService.COULD_NOT_DETERMINE + "timeout");
		ingest(detector, T0.plusSeconds(900)).ingest();

		StoredSessionModeService.Checked stored = reader().current().orElseThrow();
		assertThat(stored.mode()).isEqualTo(SessionMode.READ_ONLY);
		assertThat(stored.checkedAt()).isEqualTo(T0);
		assertThat(states.findById(IngestDataset.SESSION).orElseThrow().failing()).isTrue();
	}

	@Test
	@DisplayName("a read refused because the session ended stores NOT LOGGED IN at once")
	void refusedReadWritesAtOnce() {
		Answering detector = new Answering();
		detector.next = new Status(SessionMode.READ_ONLY, "me", "declared");
		ingest(detector, T0).ingest();

		ingest(detector, T0.plusSeconds(60)).refused(new BrokerException.SessionExpired());

		StoredSessionModeService.Checked stored = reader().current().orElseThrow();
		assertThat(stored.mode()).isEqualTo(SessionMode.NOT_LOGGED_IN);
		assertThat(stored.checkedAt()).isEqualTo(T0.plusSeconds(60));
	}

	@Test
	@DisplayName("a refusal for any other reason leaves the stored mode alone")
	void otherRefusalsDoNotTouchMode() {
		Answering detector = new Answering();
		detector.next = new Status(SessionMode.READ_ONLY, "me", "declared");
		ingest(detector, T0).ingest();

		ingest(detector, T0.plusSeconds(60)).refused(new BrokerException("timed out"));

		assertThat(reader().mode()).isEqualTo(SessionMode.READ_ONLY);
	}
}
