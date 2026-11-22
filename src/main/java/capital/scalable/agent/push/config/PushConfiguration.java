package capital.scalable.agent.push.config;

import java.time.Clock;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.PushProperties;
import capital.scalable.agent.push.client.WebPushClient;
import capital.scalable.agent.push.repository.PushSubscriptionRepository;
import capital.scalable.agent.push.service.BrowserPushService;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Browser notifications: always wired, and off until a VAPID key pair is configured. */
@Slf4j
@Configuration
public class PushConfiguration {

	@Bean
	BrowserPushService browserPush(PushProperties properties,
			PushSubscriptionRepository subscriptions, Clock clock) {
		if (!properties.isConfigured()) {
			log.info("Browser notifications are off: no VAPID key pair is configured.");
			return new BrowserPushService(subscriptions, null, "", clock);
		}
		return new BrowserPushService(subscriptions,
				new WebPushClient(properties.publicKey(), properties.privateKey(),
						properties.subject(), properties.ttl(), properties.timeout(), clock),
				properties.publicKey(), clock);
	}
}
