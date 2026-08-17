package capital.scalable.agent.config;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.service.InstrumentTableService;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Reports on the instrument table once the application is up. The store itself declares
 * itself — {@code MongoInstrumentRepository} — and a mute that silently applied to one process
 * only would be the per-machine problem the shared table exists to end.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class InstrumentConfiguration {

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
