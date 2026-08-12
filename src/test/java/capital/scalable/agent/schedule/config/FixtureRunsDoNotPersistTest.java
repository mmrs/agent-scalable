package capital.scalable.agent.schedule.config;


import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.MongoAlertStateRepository;
import capital.scalable.agent.schedule.repository.MongoCycleStateRepository;

import java.lang.reflect.Proxy;

import capital.scalable.agent.schedule.repository.AlertStateDocumentRepository;
import capital.scalable.agent.schedule.repository.CycleStateDocumentRepository;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.mongodb.core.MongoOperations;

import static org.assertj.core.api.Assertions.assertThat;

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
	private static ObjectProvider<MongoOperations> databaseAvailable() {
		return available(dummy(MongoOperations.class));
	}

	private static ObjectProvider<CycleStateDocumentRepository> documentsAvailable() {
		return available(dummy(CycleStateDocumentRepository.class));
	}

	private static ObjectProvider<AlertStateDocumentRepository> alertDocumentsAvailable() {
		return available(dummy(AlertStateDocumentRepository.class));
	}

	private static <T> ObjectProvider<T> available(T instance) {
		return new ObjectProvider<>() {
			@Override
			public T getIfAvailable() {
				return instance;
			}
		};
	}

	/** Present is all that matters here; no call on it is ever answered. */
	@SuppressWarnings("unchecked")
	private static <T> T dummy(Class<T> type) {
		return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
				(proxy, method, args) -> null);
	}

	@Test
	@DisplayName("a fixture run keeps the cycle clock in memory")
	void fixtureCycleStateIsNotPersisted() {
		CycleStateRepository repository =
				this.configuration.cycleStateRepository(documentsAvailable(), "fixtures/");

		assertThat(repository).isNotInstanceOf(MongoCycleStateRepository.class);
	}

	@Test
	@DisplayName("a fixture run keeps alert state in memory")
	void fixtureAlertStateIsNotPersisted() {
		AlertStateRepository repository =
				this.configuration.alertStateRepository(alertDocumentsAvailable(), "fixtures/");

		assertThat(repository).isNotInstanceOf(MongoAlertStateRepository.class);
	}

	@Test
	@DisplayName("a live run with a database still persists")
	void liveRunStillPersists() {
		// The guard must not have quietly disabled persistence for everyone.
		assertThat(this.configuration.cycleStateRepository(documentsAvailable(), ""))
				.isInstanceOf(MongoCycleStateRepository.class);
		assertThat(this.configuration.alertStateRepository(alertDocumentsAvailable(), ""))
				.isInstanceOf(MongoAlertStateRepository.class);
	}
}
