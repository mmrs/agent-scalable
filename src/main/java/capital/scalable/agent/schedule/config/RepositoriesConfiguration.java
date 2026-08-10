package capital.scalable.agent.schedule.config;

import capital.scalable.agent.config.FixtureRun;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;
import capital.scalable.agent.schedule.repository.InMemoryRepositories;
import capital.scalable.agent.schedule.repository.MongoAlertStateRepository;
import capital.scalable.agent.schedule.repository.MongoCycleStateRepository;
import capital.scalable.agent.schedule.repository.MongoExtremeStateRepository;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoOperations;

/**
 * Chooses where the monitor's state is kept, and says which it chose.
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
 * indistinguishable from real state once written, and the cycle clock is the worse case of the
 * two: stamping it with the current time erases the evidence of a real outage, which is exactly
 * what the coverage check exists to report. The Python agent draws the same line by writing
 * fixture runs to separate files.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class RepositoriesConfiguration {

	@Bean
	AlertStateRepository alertStateRepository(ObjectProvider<MongoOperations> mongo,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (FixtureRun.isFixtureRun(fixtures)) {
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
		if (FixtureRun.isFixtureRun(fixtures)) {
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
		if (FixtureRun.isFixtureRun(fixtures)) {
			// Fixture prices setting durable records would decorate live alerts with highs no
			// real market ever printed.
			return InMemoryRepositories.extremeState();
		}
		MongoOperations operations = mongo.getIfAvailable();
		return operations == null ? InMemoryRepositories.extremeState()
				: new MongoExtremeStateRepository(operations);
	}
}
