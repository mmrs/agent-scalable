package capital.scalable.agent.config;

import java.time.Duration;
import java.util.Arrays;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The chat bridge holds the same line as {@link AgentPropertiesTest}: no window, timeout or
 * switch defaults in code, and a missing one fails startup naming the property.
 */
class ChatPropertiesTest {

	private static final String[] COMPLETE = {
			"agent.chat.enabled=true",
			"agent.chat.backend=claude",
			"agent.chat.model=claude-haiku-4-5-20251001",
			"agent.chat.redact=false",
			"agent.chat.format=html",
			"agent.chat.header=true",
			"agent.chat.header-cache=5m",
			"agent.chat.expire-replies-after=0s",
			"agent.chat.audit=true",
			"agent.chat.audit-retention=30d",
			"agent.chat.poll-timeout=30s",
			"agent.chat.answer-timeout=2m",
			"agent.chat.session-window=8h",
			"agent.chat.reply-timeout=10s",
			"agent.chat.error-backoff=5s",
			"agent.chat.max-error-backoff=5m",
			"agent.chat.send-retries=0",
			"agent.chat.send-retry-backoff=0s",
			"agent.chat.claude.command=claude",
	};

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
			.withUserConfiguration(EnableChatProperties.class);

	private static String[] without(String property) {
		return Arrays.stream(COMPLETE)
				.filter(entry -> !entry.startsWith(property + "="))
				.toArray(String[]::new);
	}

	@Test
	@DisplayName("a complete configuration binds, window included")
	void completeConfigurationBinds() {
		this.runner.withPropertyValues(COMPLETE).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context.getBean(ChatProperties.class).sessionWindow())
					.isEqualTo(Duration.ofHours(8));
		});
	}

	@Test
	@DisplayName("a missing session window fails startup and names the property")
	void missingWindowFailsStartup() {
		this.runner.withPropertyValues(without("agent.chat.session-window")).run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure())
					.hasStackTraceContaining("session-window");
		});
	}

	@Test
	@DisplayName("a zero window is a real value — continuity off, not a failure")
	void zeroWindowBinds() {
		this.runner.withPropertyValues(without("agent.chat.session-window"))
				.withPropertyValues("agent.chat.session-window=0s")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBean(ChatProperties.class).sessionWindow())
							.isEqualTo(Duration.ZERO);
				});
	}

	@Configuration
	@EnableConfigurationProperties(ChatProperties.class)
	static class EnableChatProperties {
	}
}
