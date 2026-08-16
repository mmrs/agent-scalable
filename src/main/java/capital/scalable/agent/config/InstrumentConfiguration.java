package capital.scalable.agent.config;


import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.repository.InstrumentDocumentRepository;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.config.repository.MongoInstrumentRepository;
import capital.scalable.agent.config.service.InstrumentTableService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the instrument table, and says where it came from.
 *
 * <p>The store is chosen when the bean is created rather than by a condition, for the reason
 * {@code RepositoriesConfiguration} documents: {@code @ConditionalOnBean} on a user configuration is
 * evaluated before the repository exists, so the in-memory fallback wins even with a database.
 *
 * <p>A mute that silently applied to one process only would be the per-machine problem this design
 * exists to end.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class InstrumentConfiguration {

	@Bean
	InstrumentRepository instrumentRepository(InstrumentDocumentRepository documents) {
		// A fixture run reaches its own database, where migration 002 seeds the same rows: the
		// table is never hand-seeded now, so it cannot drift from what the migration says.
		log.info("Instrument table is persisted to MongoDB.");
		return new MongoInstrumentRepository(documents);
	}

	/**
	 * Says how many instruments the table ended up with, once the application is up.
	 *
	 * <p>Not at bean creation, which is where this check started and where it was a false alarm: the
	 * seeding migration runs after {@code instrumentTableService} is built, so a fresh database reported
	 * an empty table on every healthy start. Measured here, after the migration, where zero is wrong.
	 */
	@Bean
	ApplicationListener<ApplicationReadyEvent> instrumentTableReport(InstrumentTableService table) {
		return event -> {
			table.refresh();
			if (table.size() == 0) {
				// Loud, because everything downstream still works: verdicts are computed, briefs
				// render, and only the names and symbols are missing.
				log.error("The instrument table is EMPTY. Earnings and news will report nothing, and "
						+ "no mute is in force. Check the database and that migration 002 has run.");
			}
			else {
				log.info("Instrument table ready: {} instruments.", table.size());
			}
		};
	}
}
