package capital.scalable.agent.console.config;

import java.time.Clock;

import org.springframework.beans.factory.ObjectProvider;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.chat.service.ChatProviderSwitchService;
import capital.scalable.agent.chat.service.ChatSignInService;
import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.console.repository.SettingChangeRepository;
import capital.scalable.agent.console.service.ChatProviderRequestService;
import capital.scalable.agent.console.service.ConsoleSignInService;
import capital.scalable.agent.console.service.LoginCodeDeliveryService;
import capital.scalable.agent.console.service.LoginRateLimitService;
import capital.scalable.agent.console.service.RestartRequestService;
import capital.scalable.agent.console.service.SettingChangeService;
import capital.scalable.agent.console.service.TelegramCodeHold;
import capital.scalable.agent.platform.service.ServiceRestartService;

/**
 * The settings page's write paths: a change waits for a Telegram code, then goes to the database;
 * a restart, a switch of the chat's provider and the read-only broker sign-in each wait for their own.
 */
@Configuration
public class ConsoleSettingsConfiguration {

	@Bean
	SettingChangeService settingChangeService(SettingsService settings,
			SettingChangeRepository changes, LoginCodeDeliveryService delivery,
			ConsoleProperties properties, LoginRateLimitService limiter, Clock clock) {
		return new SettingChangeService(settings, changes, delivery, properties.login(), limiter,
				clock);
	}

	@Bean
	RestartRequestService restartRequestService(ServiceRestartService restarter,
			LoginCodeDeliveryService delivery, ConsoleProperties properties,
			LoginRateLimitService limiter, ActivityService activity, Clock clock) {
		return new RestartRequestService(restarter, new TelegramCodeHold(delivery, properties.login(),
				limiter, clock, "Nothing was restarted."), activity);
	}

	@Bean
	ChatProviderRequestService chatProviderRequestService(ChatProviderSwitchService providers,
			LoginCodeDeliveryService delivery, ConsoleProperties properties,
			LoginRateLimitService limiter, ActivityService activity, Clock clock) {
		return new ChatProviderRequestService(providers, new TelegramCodeHold(delivery,
				properties.login(), limiter, clock, "Nothing was changed."), activity);
	}

	@Bean
	ConsoleSignInService consoleSignInService(ObjectProvider<ChatSignInService> signIn,
			LoginCodeDeliveryService delivery, ConsoleProperties properties,
			LoginRateLimitService limiter, ActivityService activity, Clock clock) {
		return new ConsoleSignInService(signIn.getIfAvailable(), new TelegramCodeHold(delivery,
				properties.login(), limiter, clock, "Nothing was started."), activity);
	}
}
