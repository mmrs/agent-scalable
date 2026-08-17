package capital.scalable.agent.schedule.config;

import capital.scalable.agent.config.FixtureDatabaseEnvironmentPostProcessor;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A fixture run must not reach live state, even with a database configured.
 *
 * <p>Recorded state from fixtures is indistinguishable from real state once written. The cycle
 * clock is the worse of the two: stamping it with the current time erases the evidence of a real
 * outage, which is the one thing the coverage check exists to report.
 *
 * <p>Found by testing the Python agent for the same defect, where a single
 * {@code --offline monitor --force} reset the clock.
 *
 * <p>The separation used to be in-memory repositories. Those are gone — the agent requires a
 * database — so it is now a database of its own, and this is where that is held.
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
}
