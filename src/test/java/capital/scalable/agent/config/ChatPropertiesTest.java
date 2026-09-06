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
			"agent.chat.default-provider=claude",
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
			"agent.chat.providers.claude.cli=claude",
			"agent.chat.providers.claude.command=claude",
			"agent.chat.providers.claude.model=claude-haiku-4-5-20251001",
			"agent.chat.providers.claude.executables[0]=claude",
			"agent.chat.playbooks=playbooks",
			"agent.chat.database.uri=",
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

	@Test
	@DisplayName("a provider missing a setting fails startup naming the entry and the setting")
	void incompleteProviderFailsStartup() {
		// Completed from another CLI's defaults, a provider would run with flags meant for a
		// different program; the setting is required per entry instead.
		this.runner.withPropertyValues(without("agent.chat.providers.claude.model")).run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure())
					.hasStackTraceContaining("providers[claude].model")
					.hasStackTraceContaining("model is required");
		});
	}

	@Test
	@DisplayName("a missing default provider fails startup and names the property")
	void missingDefaultFailsStartup() {
		this.runner.withPropertyValues(without("agent.chat.default-provider")).run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).hasStackTraceContaining("default-provider");
		});
	}

	@Test
	@DisplayName("no provider at all fails startup")
	void noProviderFailsStartup() {
		String[] none = Arrays.stream(COMPLETE)
				.filter(entry -> !entry.startsWith("agent.chat.providers."))
				.toArray(String[]::new);

		this.runner.withPropertyValues(none).run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure())
					.hasStackTraceContaining("agent.chat.providers must declare");
		});
	}

	@Test
	@DisplayName("a second provider binds under its own name with its own model")
	void secondProviderBinds() {
		this.runner.withPropertyValues(COMPLETE)
				.withPropertyValues("agent.chat.providers.antigravity.cli=antigravity",
						"agent.chat.providers.antigravity.command=agy",
						"agent.chat.providers.antigravity.model=gemini-3.8-flash",
						"agent.chat.providers.antigravity.executables[0]=agy",
						"agent.chat.providers.antigravity.permissions[0]=mcp(*)")
				.run(context -> {
					assertThat(context).hasNotFailed();
					ChatProperties chat = context.getBean(ChatProperties.class);
					assertThat(chat.providers()).containsKeys("claude", "antigravity");
					assertThat(chat.providers().get("antigravity").model()).isEqualTo("gemini-3.8-flash");
					assertThat(chat.providers().get("antigravity").permissions()).containsExactly("mcp(*)");
					assertThat(chat.providers().get("claude").permissions()).isEmpty();
					assertThat(chat.defaultProviderSettings().command()).isEqualTo("claude");
				});
	}

	@Test
	@DisplayName("an empty credential binds and means no database, rather than failing the context")
	void anEmptyCredentialIsNotAFailure() {
		// No registration key any more: each CLI's servers are declared in its own checked-in
		// file, so the credential is the only database setting left.
		this.runner.withPropertyValues(COMPLETE).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context.getBean(ChatProperties.class).database().isConfigured()).isFalse();
		});
	}

	@Configuration
	@EnableConfigurationProperties(ChatProperties.class)
	static class EnableChatProperties {
	}
}
