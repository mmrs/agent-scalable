package capital.scalable.agent.ingest.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.ingest.entity.IngestStateEntity;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.ingest.repository.IngestStateRepository;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ingest state records attempts and outcomes; a failure never erases the last success")
class IngestStateServiceTest {

	private static final String DATABASE = "agent_ingest_state_test";

	private static final Instant T0 = Instant.parse("2026-12-19T10:00:00Z");

	private static MongoTestSupport.Handle mongo;

	private static IngestStateRepository repository;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		repository = mongo.repository(IngestStateRepository.class);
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

	private static IngestStateService at(Instant now) {
		return new IngestStateService(repository, Clock.fixed(now, ZoneOffset.UTC), event -> { });
	}

	@Test
	@DisplayName("attempt, success, then failure: the success time survives and the error is current")
	void failureKeepsSuccess() {
		at(T0).attempted(IngestDataset.SNAPSHOT);
		at(T0.plusSeconds(2)).succeeded(IngestDataset.SNAPSHOT);
		at(T0.plus(Duration.ofMinutes(1))).attempted(IngestDataset.SNAPSHOT);
		at(T0.plus(Duration.ofMinutes(1))).failed(IngestDataset.SNAPSHOT, "timed out");

		IngestStateEntity state = at(T0).state(IngestDataset.SNAPSHOT).orElseThrow();
		assertThat(state.lastAttempt()).isEqualTo(T0.plus(Duration.ofMinutes(1)));
		assertThat(state.lastSuccess()).isEqualTo(T0.plusSeconds(2));
		assertThat(state.lastError()).isEqualTo("timed out");
		assertThat(state.failing()).isTrue();
	}

	@Test
	@DisplayName("a later success outlives an older error")
	void recovery() {
		at(T0).failed(IngestDataset.TRANSACTIONS, "rate limited");
		at(T0.plusSeconds(60)).succeeded(IngestDataset.TRANSACTIONS);

		IngestStateEntity state = at(T0).state(IngestDataset.TRANSACTIONS).orElseThrow();
		assertThat(state.failing()).isFalse();
		assertThat(state.lastError()).isEqualTo("rate limited");
	}

	@Test
	@DisplayName("datasets are kept apart, and one never written reads as absent")
	void separate() {
		at(T0).succeeded(IngestDataset.SESSION);

		assertThat(at(T0).state(IngestDataset.SESSION)).isPresent();
		assertThat(at(T0).state(IngestDataset.SNAPSHOT)).isEmpty();
	}
}
