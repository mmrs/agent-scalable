package capital.scalable.agent.store;

import capital.scalable.agent.config.AgentProperties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoOperations;

/**
 * Chooses where state is kept, and says which it chose.
 *
 * <p>The choice is made when the bean is created rather than by a condition, because
 * {@code @ConditionalOnBean} on a user configuration is evaluated before auto-configuration has
 * defined {@code MongoOperations} — so it silently never matched, and the in-memory fallback won
 * even with a database configured and reachable. Alert state was therefore never persisted, and
 * every restart would have re-announced every open position: a failure that looks like the agent
 * being keen rather than like a bug.
 *
 * <p>An {@link ObjectProvider} resolves lazily, so this asks the question at a moment when the
 * answer is actually known.
 *
 * <p>A fixture run never persists, whatever the database says. Recorded state from fixtures is
 * indistinguishable from real state once written, and the cycle clock is the worse case of the two:
 * stamping it with the current time erases the evidence of a real outage, which is exactly what the
 * coverage check exists to report. The Python agent draws the same line by writing fixture runs to
 * separate files.
 */
@Configuration(proxyBeanMethods = false)
public class StoreConfiguration {

	private static final Logger log = LoggerFactory.getLogger(StoreConfiguration.class);

	/** True when the broker is reading recorded envelopes rather than talking to Scalable. */
	private static boolean isFixtureRun(String fixtures) {
		return !fixtures.isBlank();
	}

	@Bean
	AlertStateRepository alertStateRepository(ObjectProvider<MongoOperations> mongo,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (isFixtureRun(fixtures)) {
			log.info("Fixture run — alert state is in memory and will not reach the database.");
			return InMemoryRepositories.alertState();
		}
		MongoOperations operations = mongo.getIfAvailable();
		if (operations == null) {
			// Said out loud: running without persistence is a legitimate mode, but discovering it
			// by noticing repeated alerts is not.
			log.warn("No database configured — alert state is in memory and will not survive a "
					+ "restart. A restart will re-seed rather than re-announce, but nothing is kept.");
			return InMemoryRepositories.alertState();
		}
		log.info("Alert state is persisted to MongoDB.");
		return new MongoAlertStateRepository(operations);
	}

	@Bean
	CycleStateRepository cycleStateRepository(ObjectProvider<MongoOperations> mongo,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (isFixtureRun(fixtures)) {
			// The important half. A fixture cycle that stamped the live clock would report the
			// monitoring as current and hide a genuine outage.
			log.info("Fixture run — the cycle clock is in memory and the live one is left alone.");
			return InMemoryRepositories.cycleState();
		}
		MongoOperations operations = mongo.getIfAvailable();
		return operations == null ? InMemoryRepositories.cycleState()
				: new MongoCycleStateRepository(operations);
	}

	@Bean
	ExtremeStateRepository extremeStateRepository(ObjectProvider<MongoOperations> mongo,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (isFixtureRun(fixtures)) {
			// Fixture prices setting durable records would decorate live alerts with highs no
			// real market ever printed.
			return InMemoryRepositories.extremeState();
		}
		MongoOperations operations = mongo.getIfAvailable();
		return operations == null ? InMemoryRepositories.extremeState()
				: new MongoExtremeStateRepository(operations);
	}

	@Bean
	RetentionIndexes retentionIndexes(ObjectProvider<MongoOperations> mongo,
			AgentProperties properties) {
		MongoOperations operations = mongo.getIfAvailable();
		return operations == null ? null : new RetentionIndexes(operations, properties);
	}

	/**
	 * Applies retention once the context is up.
	 *
	 * <p>The bean above was being built and never called, so no window was ever enforced. Startup
	 * is the right moment because a window edited in configuration should take effect on the next
	 * boot with no changelog to author (design D11), and because it is the one moment guaranteed to
	 * happen on every machine that runs the server.
	 *
	 * <p>Skipped on fixture runs for the same reason the clock and alert state are: index changes
	 * are writes, and a fixture run must leave the real database exactly as it found it.
	 */
	@Bean
	ApplicationRunner applyRetention(ObjectProvider<RetentionIndexes> indexes,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		return args -> {
			RetentionIndexes retention = indexes.getIfAvailable();
			if (retention == null) {
				log.info("No database — retention is not applied.");
			}
			else if (isFixtureRun(fixtures)) {
				log.info("Fixture run — retention is not applied and the database is left alone.");
			}
			else {
				retention.applyAndReport();
			}
		};
	}
}
