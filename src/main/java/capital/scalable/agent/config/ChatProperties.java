package capital.scalable.agent.config;

import java.time.Duration;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Everything the inbound chat bridge is allowed to decide, bound in one place.
 *
 * <p>Same rule as {@code AgentProperties}: no window, timeout or switch is written in code, and a
 * missing one fails the context by name rather than defaulting quietly. The two credentials are the
 * deliberate exception — they carry no default and an absent one means the bridge does not run,
 * which is the safe reading of "unconfigured".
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
		 * Where the full question/answer record is written.
		 *
		 * <p>A local file rather than a collection, and that is a privacy decision, not an oversight.
		 * Every other piece of state moved to the database so a second machine can resume from it;
		 * this one is the transcript of what was asked about a real brokerage account, and there is
		 * no portability argument that needs it in the cloud.
		 */
		@NotNull(message = "agent.chat.audit-file is required")
		String auditFile,

		@NotNull(message = "agent.chat.poll-timeout is required")
		Duration pollTimeout,

		@NotNull(message = "agent.chat.answer-timeout is required")
		Duration answerTimeout,

		@NotNull(message = "agent.chat.reply-timeout is required")
		Duration replyTimeout,

		@NotNull(message = "agent.chat.error-backoff is required")
		Duration errorBackoff,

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
			 * <p>Order matters and is preserved: {@code --allowedTools} is variadic, so it swallows
			 * every token after it and must stay last. In headless mode a tool that is not listed
			 * is denied with no prompt, so this list is the difference between the model searching
			 * the web and answering from memory.
			 */
			List<String> extraArgs) {

		public ClaudeProperties {
			extraArgs = extraArgs == null ? List.of() : List.copyOf(extraArgs);
		}
	}
}
