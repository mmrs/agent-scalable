package capital.scalable.agent.config;

import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.StringUtils;

/**
 * Sends a fixture run's writes to a database of its own.
 *
 * <p>Fixture state used to be kept out of the real database by being kept in memory, and the
 * in-memory repositories are gone.
 *
 * <p>A suffixed database is where that separation cannot be forgotten: this runs for every launch,
 * so a fixture run cannot reach live state even when nobody passed a flag.
 *
 * <p>What that protects is specific — a fixture cycle stamping the live clock would report the
 * monitoring as current and hide a real outage, and fixture trades in the ledger would be
 * indistinguishable from real ones once written.
 */
@Order(Ordered.LOWEST_PRECEDENCE)
public class FixtureDatabaseEnvironmentPostProcessor implements EnvironmentPostProcessor {

	static final String PROPERTY = "spring.mongodb.database";

	static final String SUFFIX = "-fixtures";

	@Override
	public void postProcessEnvironment(ConfigurableEnvironment environment,
			SpringApplication application) {
		if (!FixtureRun.isFixtureRun(environment.getProperty("agent.broker.fixtures", ""))) {
			return;
		}
		String database = environment.getProperty(PROPERTY, "");
		// Nothing to suffix, or already suffixed: the second matters because this runs again for
		// a nested context and must not produce "…-fixtures-fixtures".
		if (!StringUtils.hasText(database) || database.endsWith(SUFFIX)) {
			return;
		}
		environment.getPropertySources().addFirst(new MapPropertySource("fixture-database",
				Map.of(PROPERTY, database + SUFFIX)));
	}
}
