package capital.scalable.agent.chat.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * The provider one chat has chosen, keyed by the chat id.
 *
 * <p>Keyed for the reason the conversation is: a choice is per chat by nature, and a singleton
 * would share one across chats the day authorisation is widened.
 *
 * <p>No TTL. A choice the user made stands until they make another; nothing about it goes stale.
 */
@Document(ChatProviderEntity.COLLECTION)
public record ChatProviderEntity(

		/** The Telegram chat that chose. */
		@Id String id,

		/** The name under {@code agent.chat.providers} the chat selected. */
		String provider,

		@LastModifiedDate Instant savedAt) {

	public static final String COLLECTION = "chat_provider";

	public static ChatProviderEntity of(String chatId, String provider) {
		return new ChatProviderEntity(chatId, provider, null);
	}
}
