package capital.scalable.agent.schedule.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.FixtureDatabaseEnvironmentPostProcessor;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A fixture run must not reach live state, even with a database configured.
 *
 * <p>Recorded state from fixtures is indistinguishable from real state once written. The cycle
 * clock is the worse of the two: stamping it with the current time erases the evidence of a real
 * outage, which is the one thing the coverage check exists to report.
 *
 * <p>The separation is a database of its own: the agent requires a database, so a fixture run
 * gets one rather than an in-memory store, and this is where that is held.
 */
class FixtureRunsDoNotPersistTest {

	private static final FixtureDatabaseEnvironmentPostProcessor PROCESSOR =
			new FixtureDatabaseEnvironmentPostProcessor();

	private static String databaseFor(String fixtures, String configured) {
		MockEnvironment environment = new MockEnvironment();
		environment.setProperty("agent.broker.fixtures", fixtures);
		environment.setProperty("spring.mongodb.database", configured);
		PROCESSOR.postProcessEnvironment(environment, null);
		return environment.getProperty("spring.mongodb.database");
	}

	@Test
	@DisplayName("a fixture run is sent to a database of its own")
	void fixtureRunGetsItsOwnDatabase() {
		assertThat(databaseFor("tests/fixtures", "agent-scalable"))
				.isEqualTo("agent-scalable-fixtures");
	}

	@Test
	@DisplayName("a live run writes where it was told to, so the guard has not disabled persistence")
	void liveRunIsUntouched() {
		assertThat(databaseFor("", "agent-scalable")).isEqualTo("agent-scalable");
	}

	@Test
	@DisplayName("applying it twice does not compound the suffix")
	void suffixIsNotRepeated() {
		// A nested context re-runs every EnvironmentPostProcessor, and "…-fixtures-fixtures" would
		// be a third database that neither side ever looks at.
		assertThat(databaseFor("tests/fixtures", "agent-scalable-fixtures"))
				.isEqualTo("agent-scalable-fixtures");
	}

	@Test
	@DisplayName("no configured database means nothing to redirect, and no invented name")
	void noDatabaseIsLeftAlone() {
		assertThat(databaseFor("tests/fixtures", "")).isEmpty();
	}

	@Test
	@DisplayName("Spring Boot finds the guard under the name it looks up at launch")
	void guardIsRegistered() {
		// The key in spring.factories is a string: when Boot moves the interface, a stale key still
		// compiles and the guard never runs.
		assertThat(SpringFactoriesLoader.forDefaultResourceLocation().load(EnvironmentPostProcessor.class,
				SpringFactoriesLoader.ArgumentResolver.none(), (type, name, failure) -> { }))
				.hasAtLeastOneElementOfType(FixtureDatabaseEnvironmentPostProcessor.class);
	}
}
