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
	 * <p>Not at bean creation, because the migrations and the first account read come after it. Zero is
	 * normal on a fresh database: discovery adds each name the account read sees.
	 */
	@Bean
	ApplicationListener<ApplicationReadyEvent> instrumentTableReport(InstrumentTableService table) {
		return event -> {
			table.refresh();
			log.info("Instrument table ready: {} instruments.", table.size());
		};
	}
}
