package capital.scalable.agent.chat.repository;

import capital.scalable.agent.chat.entity.ChatConversationEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code chat_conversation} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link ChatConversationRepository} rather than injected directly — the port
 * exists so tests can double a two-method contract instead of this twenty-method interface.
 */
public interface ChatConversationDocumentRepository
		extends MongoRepository<ChatConversationEntity, String> {
}
