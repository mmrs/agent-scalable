package capital.scalable.agent.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The fixture guard, in a context that actually booted.
 *
 * <p>{@code FixtureRunsDoNotPersistTest} drives the post-processor with a {@code MockEnvironment},
 * which proves the string logic and nothing about the wiring.
 *
 * <p>If the processor silently stopped being applied, no test would fail — a fixture run would
 * simply start writing to the live database name, which inside a throwaway container looks exactly
 * like success.
 *
 * <p>So this asserts the property where it matters: the database this context resolved is the
 * suffixed one, and every subclass of {@code BaseIT} is a fixture run.
 */
@DisplayName("fixture runs reach their own database")
class FixtureDatabaseIsSeparateTest extends BaseIT {

	@Autowired
	private MongoTemplate mongo;

	@Test
	@DisplayName("the resolved database carries the fixture suffix")
	void fixtureDatabaseIsSuffixed() {
		String database = this.mongo.getMongoDatabaseFactory().getMongoDatabase().getName();

		assertThat(database)
				.as("a fixture run must not resolve the database a real account is monitored from")
				.endsWith("-fixtures")
				.isEqualTo("agent_base_it-fixtures");
	}
}
