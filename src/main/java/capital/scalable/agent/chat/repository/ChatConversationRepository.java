package capital.scalable.agent.chat.repository;

import java.time.Instant;
import java.util.Optional;

/**
 * The conversation the chat bridge could resume for a chat, if a question arrives soon enough.
 *
 * <p>Durable so continuity survives a restart. Absent means no conversation — the same state a
 * closed window produces. Writing the next conversation replaces the old one; clearing exists for
 * exactly one case, a pointer the CLI has refused, which nothing would ever overwrite otherwise.
 */
public interface ChatConversationRepository {

	/**
	 * A resumable conversation.
	 *
	 * @param resumeId the CLI's handle for continuing it
	 * @param completedAt when its last answer was delivered
	 * @param redacted the redaction posture it was held under — a conversation from before a
	 *     posture change must not be resumed, since its transcript cannot be retracted
	 * @param provider which provider issued the id; only that provider may be handed it back
	 */
	record Conversation(String resumeId, Instant completedAt, boolean redacted, String provider) {
	}

	/** Empty when none was ever stored for this chat, or the stored document is incomplete. */
	Optional<Conversation> read(String chatId);

	void write(String chatId, Conversation conversation);

	/** Forgets the chat's conversation — for a pointer the CLI has already refused. */
	void clear(String chatId);
}
