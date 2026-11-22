package capital.scalable.agent.console.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.console.repository.SettingChangeRepository;
import capital.scalable.agent.console.service.LoginCodeDeliveryService;
import capital.scalable.agent.console.service.LoginRateLimitService;
import capital.scalable.agent.console.service.SettingChangeService;

/** The settings page's write path: a change waits for a Telegram code, then goes to the database. */
@Configuration
public class ConsoleSettingsConfiguration {

	@Bean
	SettingChangeService settingChangeService(SettingsService settings,
			SettingChangeRepository changes, LoginCodeDeliveryService delivery,
			ConsoleProperties properties, LoginRateLimitService limiter, Clock clock) {
		return new SettingChangeService(settings, changes, delivery, properties.login(), limiter,
				clock);
	}
}
