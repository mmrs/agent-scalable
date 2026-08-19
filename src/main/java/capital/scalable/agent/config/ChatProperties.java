package capital.scalable.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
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

		@NotNull(message = "agent.chat.backend is required")
		String backend,

		@NotNull(message = "agent.chat.model is required")
		String model,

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
		 * <p>Telegram answered a 49 KB file with Gateway Timeout on 13.08.2026 and the report was
		 * lost: nothing below the model retried, so a transient blip cost the whole answer.
		 */
		@NotNull(message = "agent.chat.send-retries is required")
		Integer sendRetries,

		@NotNull(message = "agent.chat.send-retry-backoff is required")
		Duration sendRetryBackoff,

		/** The bot token. Absent means the bridge does not run. */
		String token,

		/** The one chat that may talk to the agent. Absent means the bridge answers nobody. */
		String id,

		@Valid @NotNull(message = "agent.chat.claude is required")
		ClaudeProperties claude) {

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

	/** Everything needed to run one question through Claude Code headless. */
	public record ClaudeProperties(

			@NotNull(message = "agent.chat.claude.command is required")
			String command,

			/**
			 * Flags appended to {@code claude -p}, in order.
			 *
			 * <p>Order matters and is preserved: {@code --allowedTools} is variadic, so it swallows every
			 * token after it and must stay last. In headless mode an unlisted tool is denied with no prompt,
			 * so this list decides whether the model searches the web or answers from memory.
			 */
			List<String> extraArgs) {

		public ClaudeProperties {
			extraArgs = Objects.isNull(extraArgs) ? List.of() : List.copyOf(extraArgs);
		}
	}
}
