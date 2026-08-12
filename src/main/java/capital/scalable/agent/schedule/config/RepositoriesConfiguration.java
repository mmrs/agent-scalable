package capital.scalable.agent.schedule.config;

import java.util.Objects;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.FixtureRun;
import capital.scalable.agent.schedule.repository.AlertStateDocumentRepository;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateDocumentRepository;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateDocumentRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;
import capital.scalable.agent.schedule.repository.InMemoryAlertStateRepository;
import capital.scalable.agent.schedule.repository.InMemoryCycleStateRepository;
import capital.scalable.agent.schedule.repository.InMemoryExtremeStateRepository;
import capital.scalable.agent.schedule.repository.MongoAlertStateRepository;
import capital.scalable.agent.schedule.repository.MongoCycleStateRepository;
import capital.scalable.agent.schedule.repository.MongoExtremeStateRepository;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Chooses where the monitor's state is kept, and says which it chose.
 *
 * <p>Decided at creation through an {@link ObjectProvider}, not by {@code @ConditionalOnBean}: that
 * is evaluated before auto-configuration defines {@code MongoOperations}, so it never matched and the
 * in-memory fallback won even with a reachable database — every restart re-announcing every position.
 *
 * <p>A fixture run never persists, whatever the database says: fixture state is indistinguishable
 * from real once written, and stamping the cycle clock would erase the evidence of a real outage.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class RepositoriesConfiguration {

	@Bean
	AlertStateRepository alertStateRepository(ObjectProvider<AlertStateDocumentRepository> documents,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (FixtureRun.isFixtureRun(fixtures)) {
			log.info("Fixture run — alert state is in memory and will not reach the database.");
			return new InMemoryAlertStateRepository();
		}
		AlertStateDocumentRepository stored = documents.getIfAvailable();
		if (Objects.isNull(stored)) {
			// Said out loud: running without persistence is a legitimate mode, but discovering it
			// by noticing repeated alerts is not.
			log.warn("No database configured — alert state is in memory and will not survive a "
					+ "restart. A restart will re-seed rather than re-announce, but nothing is kept.");
			return new InMemoryAlertStateRepository();
		}
		log.info("Alert state is persisted to MongoDB.");
		return new MongoAlertStateRepository(stored);
	}

	@Bean
	CycleStateRepository cycleStateRepository(ObjectProvider<CycleStateDocumentRepository> documents,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (FixtureRun.isFixtureRun(fixtures)) {
			// The important half. A fixture cycle that stamped the live clock would report the
			// monitoring as current and hide a genuine outage.
			log.info("Fixture run — the cycle clock is in memory and the live one is left alone.");
			return new InMemoryCycleStateRepository();
		}
		CycleStateDocumentRepository stored = documents.getIfAvailable();
		return stored == null ? new InMemoryCycleStateRepository()
				: new MongoCycleStateRepository(stored);
	}

	@Bean
	ExtremeStateRepository extremeStateRepository(
			ObjectProvider<ExtremeStateDocumentRepository> documents,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (FixtureRun.isFixtureRun(fixtures)) {
			// Fixture prices setting durable records would decorate live alerts with highs no
			// real market ever printed.
			return new InMemoryExtremeStateRepository();
		}
		ExtremeStateDocumentRepository stored = documents.getIfAvailable();
		return stored == null ? new InMemoryExtremeStateRepository()
				: new MongoExtremeStateRepository(stored);
	}
}
