package capital.scalable.agent.health.config;

import java.time.Clock;
import java.time.ZoneId;
import java.util.function.Supplier;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.mongodb.core.MongoTemplate;

import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.ingest.repository.IngestStateRepository;
import capital.scalable.agent.config.SessionExpiryProperties;
import capital.scalable.agent.health.service.HealthService;
import capital.scalable.agent.health.service.SessionStatusService;
import capital.scalable.agent.jobs.service.JobMonitorService;
import capital.scalable.agent.platform.service.PowerSourceService;

/** The agent's own health and its broker session as recorded, read by the console's pages. */
@Configuration
public class HealthConfiguration {

	@Bean
	HealthService healthService(MongoTemplate mongo, IngestStateRepository ingestStates, SettingsService settings, JobMonitorService jobs,
			PowerSourceService power, Supplier<AgentProperties> agent, Environment environment, Clock clock, ZoneId localZone) {
		return new HealthService(mongo, ingestStates, settings, jobs, power, agent, environment, clock, localZone);
	}

	@Bean
	SessionStatusService sessionStatusService(MongoTemplate mongo, Supplier<SessionExpiryProperties> expiry,
			Clock clock) {
		return new SessionStatusService(mongo, expiry, clock);
	}
}
