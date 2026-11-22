package capital.scalable.agent.config;

import java.util.function.Supplier;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * The live form of each settings record, for a reader that takes a {@code Supplier} of one.
 *
 * <p>Each finds the sync engine lazily, so a reader the engine itself depends on can take one.
 *
 * <p>Primary over the record bean itself, which is also a {@code Supplier} of itself so a test can
 * pass fixed values: anything that asks for a supplier at runtime gets the last synced record.
 */
@Configuration
public class LiveSettingsConfiguration {

	@Bean
	@Primary
	Supplier<AgentProperties> liveAgent(ObjectProvider<LiveSettings> settings) {
		return () -> settings.getObject().get(AgentProperties.class);
	}

	@Bean
	@Primary
	Supplier<ScheduledReportsProperties> liveScheduledReports(ObjectProvider<LiveSettings> settings) {
		return () -> settings.getObject().get(ScheduledReportsProperties.class);
	}

	@Bean
	@Primary
	Supplier<EarningsProperties> liveEarnings(ObjectProvider<LiveSettings> settings) {
		return () -> settings.getObject().get(EarningsProperties.class);
	}

	@Bean
	@Primary
	Supplier<EarningsReactionProperties> liveEarningsReaction(ObjectProvider<LiveSettings> settings) {
		return () -> settings.getObject().get(EarningsReactionProperties.class);
	}

	@Bean
	@Primary
	Supplier<ReminderProperties> liveReminders(ObjectProvider<LiveSettings> settings) {
		return () -> settings.getObject().get(ReminderProperties.class);
	}

	@Bean
	@Primary
	Supplier<JobsProperties> liveJobs(ObjectProvider<LiveSettings> settings) {
		return () -> settings.getObject().get(JobsProperties.class);
	}

	@Bean
	@Primary
	Supplier<PowerProperties> livePower(ObjectProvider<LiveSettings> settings) {
		return () -> settings.getObject().get(PowerProperties.class);
	}

	@Bean
	@Primary
	Supplier<SessionExpiryProperties> liveSessionExpiry(ObjectProvider<LiveSettings> settings) {
		return () -> settings.getObject().get(SessionExpiryProperties.class);
	}
}
