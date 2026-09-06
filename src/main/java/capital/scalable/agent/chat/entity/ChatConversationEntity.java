package capital.scalable.agent.chat.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * The conversation the chat bridge would resume for one chat, keyed by the chat id.
 *
 * <p>Keyed rather than a singleton on purpose: the bridge answers one chat today, but a
 * conversation is per-chat by nature, and a singleton would silently share one context across
 * chats the day authorisation is ever widened.
 *
 * <p>Only a pointer: the conversation itself lives in the CLI's own store, reachable through
 * {@code resumeId}.
 *
 * <p>No TTL — the window is judged against {@code completedAt} at read time, so an expired
 * conversation is simply one nothing resumes, and a TTL would be a second clock saying the same.
 */
@Document(ChatConversationEntity.COLLECTION)
public record ChatConversationEntity(

		/** The Telegram chat this conversation belongs to. */
		@Id String id,

		/** What the CLI takes to continue this conversation — {@code claude --resume}, {@code agy --conversation}. */
		String resumeId,

		/** When the conversation's last answer was delivered — the window's anchor. */
		Instant completedAt,

		/** The redaction posture the conversation was held under; a mismatch severs it. */
		Boolean redacted,

		/** Which provider issued {@code resumeId}; a mismatch severs it, and absence is unresumable. */
		String provider,

		@LastModifiedDate Instant savedAt) {

	public static final String COLLECTION = "chat_conversation";

	public static ChatConversationEntity of(String chatId, String resumeId, Instant completedAt,
			boolean redacted, String provider) {
		return new ChatConversationEntity(chatId, resumeId, completedAt, redacted, provider, null);
	}
}
