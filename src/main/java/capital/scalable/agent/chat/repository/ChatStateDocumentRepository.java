package capital.scalable.agent.chat.repository;

import capital.scalable.agent.chat.entity.ChatStateEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code chat_state} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link ChatProviderRepository} and {@link ChatConversationRepository}: the
 * bridge reads a choice and a conversation, not a document.
 */
public interface ChatStateDocumentRepository extends MongoRepository<ChatStateEntity, String> {
}
