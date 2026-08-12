package capital.scalable.agent.chat.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * The Telegram queue position, one document.
 *
 * <p>No TTL, ever — the same rule that protects the cycle clock. Expiring it would make the next
 * poll replay the backlog, which is the exact failure the offset exists to prevent.
 */
@Document("chat_offset")
public record ChatOffsetEntity(

		@Id String id,

		Long offset,

		@LastModifiedDate Instant savedAt) {

	public static final String TELEGRAM = "telegram";

	public static ChatOffsetEntity telegram(long offset) {
		return new ChatOffsetEntity(TELEGRAM, offset, null);
	}
}
