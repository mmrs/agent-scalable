package capital.scalable.agent.schedule.config;


import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.MongoAlertStateRepository;
import capital.scalable.agent.schedule.repository.MongoCycleStateRepository;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.mongodb.core.MongoOperations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * A fixture run must not reach live persistence, even with a database configured.
 *
 * <p>Recorded state from fixtures is indistinguishable from real state once written. The cycle
 * clock is the worse of the two: stamping it with the current time erases the evidence of a real
 * outage, which is the one thing the coverage check exists to report. Found by testing the Python
 * agent for the same defect, where a single {@code --offline monitor --force} reset the clock.
 */
class FixtureRunsDoNotPersistTest {

	private final RepositoriesConfiguration configuration = new RepositoriesConfiguration();

	/** A database that is present and reachable — the case where the mistake is possible. */
	@SuppressWarnings("unchecked")
	private static ObjectProvider<MongoOperations> databaseAvailable() {
		ObjectProvider<MongoOperations> provider = mock(ObjectProvider.class);
		org.mockito.Mockito.when(provider.getIfAvailable()).thenReturn(mock(MongoOperations.class));
		return provider;
	}

	@Test
	@DisplayName("a fixture run keeps the cycle clock in memory")
	void fixtureCycleStateIsNotPersisted() {
		CycleStateRepository repository =
				this.configuration.cycleStateRepository(databaseAvailable(), "fixtures/");

		assertThat(repository).isNotInstanceOf(MongoCycleStateRepository.class);
	}

	@Test
	@DisplayName("a fixture run keeps alert state in memory")
	void fixtureAlertStateIsNotPersisted() {
		AlertStateRepository repository =
				this.configuration.alertStateRepository(databaseAvailable(), "fixtures/");

		assertThat(repository).isNotInstanceOf(MongoAlertStateRepository.class);
	}

	@Test
	@DisplayName("a live run with a database still persists")
	void liveRunStillPersists() {
		// The guard must not have quietly disabled persistence for everyone.
		assertThat(this.configuration.cycleStateRepository(databaseAvailable(), ""))
				.isInstanceOf(MongoCycleStateRepository.class);
		assertThat(this.configuration.alertStateRepository(databaseAvailable(), ""))
				.isInstanceOf(MongoAlertStateRepository.class);
	}
}
