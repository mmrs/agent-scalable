package capital.scalable.agent.chat.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * What the chat bridge remembers about one chat, keyed by the chat id: the provider it chose and
 * the conversation it would resume.
 *
 * <p>Keyed rather than a singleton on purpose: a choice and a conversation are per chat by
 * nature, and a singleton would silently share them across chats the day authorisation is widened.
 *
 * <p>The two halves have different lives. The choice stands until the user makes another; the
 * conversation is only a pointer into the CLI's own store, forgotten whenever the CLI refuses it.
 * Forgetting one must never touch the other, so each is written and cleared on its own fields.
 *
 * <p>No TTL — the conversation window is judged against {@code completedAt} at read time.
 */
@Document(ChatStateEntity.COLLECTION)
public record ChatStateEntity(

		/** The Telegram chat this state belongs to. */
		@Id String id,

		/** The name under {@code agent.chat.providers} the chat selected; blank means the default. */
		String provider,

		/** What the CLI takes to continue the conversation — {@code claude --resume}, {@code agy --conversation}. */
		String resumeId,

		/** When the conversation's last answer was delivered — the window's anchor. */
		Instant completedAt,

		/** The redaction posture the conversation was held under; a mismatch severs it. */
		Boolean redacted,

		/** Which provider issued {@code resumeId}; a mismatch severs it, and absence is unresumable. */
		String resumeProvider,

		@LastModifiedDate Instant savedAt) {

	public static final String COLLECTION = "chat_state";

	public static ChatStateEntity empty(String chatId) {
		return new ChatStateEntity(chatId, null, null, null, null, null, null);
	}

	public ChatStateEntity withProvider(String chosen) {
		return new ChatStateEntity(this.id, chosen, this.resumeId, this.completedAt, this.redacted,
				this.resumeProvider, this.savedAt);
	}

	public ChatStateEntity withConversation(String resume, Instant completed, boolean redact,
			String issuer) {
		return new ChatStateEntity(this.id, this.provider, resume, completed, redact, issuer,
				this.savedAt);
	}

	/** Drops the conversation and keeps the choice. */
	public ChatStateEntity withoutConversation() {
		return new ChatStateEntity(this.id, this.provider, null, null, null, null, this.savedAt);
	}
}
