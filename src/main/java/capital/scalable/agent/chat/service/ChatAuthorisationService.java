package capital.scalable.agent.chat.service;

import java.util.Objects;

/**
 * Decides whether a chat may talk to the agent.
 *
 * <p>A bot token is a URL. Anyone who obtains one can message the bot, so this check is what
 * stands between a leaked token and someone reading a real brokerage account. It is exact-match
 * against a single configured chat — not a prefix, not a list, not a pattern.
 *
 * <p>A rejection is recorded rather than silently dropped: an unauthorised message is the first
 * sign a token has escaped, and a bot that discards it quietly destroys that evidence.
 */
public class ChatAuthorisationService {

	/** What was decided about one inbound message, and why. */
	public record Decision(boolean authorised, String chatId, String reason) {
	}

	private final String allowedChatId;

	public ChatAuthorisationService(String allowedChatId) {
		this.allowedChatId = Objects.isNull(allowedChatId) ? "" : allowedChatId.strip();
	}

	/** False when no chat is configured at all — the bot must not answer anyone by default. */
	public boolean isConfigured() {
		return !this.allowedChatId.isEmpty();
	}

	public Decision decide(String chatId) {
		String candidate = Objects.isNull(chatId) ? "" : chatId.strip();

		if (!isConfigured()) {
			// Unconfigured must never mean "allow everyone"; it means the bot is not usable.
			return new Decision(false, candidate, "no chat is configured; the bot answers nobody");
		}
		if (candidate.isEmpty()) {
			return new Decision(false, candidate, "message carried no chat id");
		}
		if (!this.allowedChatId.equals(candidate)) {
			return new Decision(false, candidate, "chat is not the configured one");
		}
		return new Decision(true, candidate, "authorised");
	}
}
