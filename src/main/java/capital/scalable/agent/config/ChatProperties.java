package capital.scalable.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Everything the inbound chat bridge is allowed to decide, bound in one place.
 *
 * <p>Same rule as {@code AgentProperties}: no window, timeout or switch is written in code, and a
 * missing one fails the context by name rather than defaulting quietly. The two credentials are the
 * exception — absent means the bridge does not run, which is the safe reading of "unconfigured".
 */
@Validated
@ConfigurationProperties(prefix = "agent.chat")
public record ChatProperties(

		@NotNull(message = "agent.chat.enabled is required")
		Boolean enabled,

		/** Which provider answers a chat that has chosen none; must name a key of the map. */
		@NotNull(message = "agent.chat.default-provider is required")
		String defaultProvider,

		/**
		 * Every CLI that may answer, keyed by the name the chat's switch command selects.
		 *
		 * <p>Only what cannot be the same for two CLIs lives in an entry. Everything else in this
		 * record describes the bridge, and a switch must change none of it.
		 */
		@Valid @NotEmpty(message = "agent.chat.providers must declare at least one provider")
		Map<String, ProviderProperties> providers,

		@NotNull(message = "agent.chat.redact is required")
		Boolean redact,

		/** {@code html} renders bold and links; {@code plain} sends the flattened text. */
		@NotNull(message = "agent.chat.format is required")
		String format,

		@NotNull(message = "agent.chat.header is required")
		Boolean header,

		@NotNull(message = "agent.chat.header-cache is required")
		Duration headerCache,

		/** Zero keeps replies in the chat; anything else deletes the bot's own after that long. */
		@NotNull(message = "agent.chat.expire-replies-after is required")
		Duration expireRepliesAfter,

		@NotNull(message = "agent.chat.audit is required")
		Boolean audit,

		/**
		 * How long a stored exchange is kept before the TTL index removes it.
		 *
		 * <p>The bound on how long a real account's questions are held, which is what makes moving
		 * the transcript off the machine reasonable rather than open-ended.
		 */
		@NotNull(message = "agent.chat.audit-retention is required")
		Duration auditRetention,

		@NotNull(message = "agent.chat.poll-timeout is required")
		Duration pollTimeout,

		@NotNull(message = "agent.chat.answer-timeout is required")
		Duration answerTimeout,

		/**
		 * How long a conversation stays resumable, measured from the last answer's delivery.
		 *
		 * <p>The whole session policy: a question inside the window resumes the previous headless
		 * session, a later one starts fresh. Zero disables continuity outright.
		 */
		@NotNull(message = "agent.chat.session-window is required")
		Duration sessionWindow,

		@NotNull(message = "agent.chat.reply-timeout is required")
		Duration replyTimeout,

		@NotNull(message = "agent.chat.error-backoff is required")
		Duration errorBackoff,

		@NotNull(message = "agent.chat.max-error-backoff is required")
		Duration maxErrorBackoff,

		/**
		 * Extra attempts for a report upload whose failure says nothing about the request.
		 *
		 * <p>Telegram answers a large file with Gateway Timeout from time to time. With nothing
		 * below the model retrying, a transient blip costs the whole answer.
		 */
		@NotNull(message = "agent.chat.send-retries is required")
		Integer sendRetries,

		@NotNull(message = "agent.chat.send-retry-backoff is required")
		Duration sendRetryBackoff,

		/** The bot token. Absent means the bridge does not run. */
		String token,

		/** The one chat that may talk to the agent. Absent means the bridge answers nobody. */
		String id,

		/** Where the playbooks live — the one source the skills link to and the server serves. */
		@NotNull(message = "agent.chat.playbooks is required")
		String playbooks,

		/** The database as chat may read it; global, since a credential is not a CLI's. */
		@Valid @NotNull(message = "agent.chat.database is required")
		DatabaseProperties database) {

	public boolean isEnabled() {
		return Boolean.TRUE.equals(this.enabled);
	}

	public boolean isRedacted() {
		return Boolean.TRUE.equals(this.redact);
	}

	public boolean isHeaderShown() {
		return Boolean.TRUE.equals(this.header);
	}

	public boolean isAudited() {
		return Boolean.TRUE.equals(this.audit);
	}

	/** True when replies are sent as Telegram HTML rather than flattened first. */
	public boolean isHtml() {
		return "html".equalsIgnoreCase(this.format);
	}

	/**
	 * The database registration handed to every chat child.
	 *
	 * <p>The credential is chat's own read-only user, never the agent's writer, and absent it
	 * means chat has no database at all — the safe reading of "unconfigured".
	 */
	public record DatabaseProperties(

			/**
			 * The read-only user's connection string. Empty leaves the server registered but
			 * unable to connect — the registration is per CLI now, not per server.
			 */
			String uri) {

		public boolean isConfigured() {
			return Objects.nonNull(this.uri) && !this.uri.isBlank();
		}
	}

	/** The provider answering by default. */
	public ProviderProperties defaultProviderSettings() {
		return this.providers.get(this.defaultProvider);
	}

	/**
	 * Everything needed to run one question through one CLI headless.
	 *
	 * <p>Nothing here defaults in code: a provider missing a setting fails startup naming the
	 * entry and the setting, because a CLI completed from another CLI's defaults would run with
	 * flags meant for a different program.
	 */
	public record ProviderProperties(

			/** Which adapter runs it — {@code claude} or {@code antigravity}. */
			@NotNull(message = "cli is required for every agent.chat.providers entry")
			String cli,

			@NotNull(message = "command is required for every agent.chat.providers entry")
			String command,

			/** Named per provider: a model name valid for one CLI is meaningless to another. */
			@NotNull(message = "model is required for every agent.chat.providers entry")
			String model,

			/**
			 * The executables the child may run, by name — its PATH names one private directory
			 * holding links to exactly these. The command's own name is implied.
			 */
			@NotNull(message = "executables is required for every agent.chat.providers entry")
			List<String> executables,

			/**
			 * Flags appended to the headless invocation, in order.
			 *
			 * <p>Order matters and is preserved: Claude Code's {@code --allowedTools} is variadic,
			 * so it swallows every token after it and must stay last. In headless mode an unlisted
			 * tool is denied with no prompt, so this list decides what the model may reach.
			 */
			List<String> extraArgs,

			/**
			 * The CLI's own permission rules for the child, for a CLI that reads them from a file
			 * rather than a flag. Written into the child's private home; nothing else reads it.
			 */
			List<String> permissions) {

		public ProviderProperties {
			extraArgs = Objects.isNull(extraArgs) ? List.of() : List.copyOf(extraArgs);
			permissions = Objects.isNull(permissions) ? List.of() : List.copyOf(permissions);
		}
	}
}
