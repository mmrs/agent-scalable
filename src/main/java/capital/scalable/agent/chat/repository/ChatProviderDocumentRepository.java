package capital.scalable.agent.chat.repository;

import capital.scalable.agent.chat.entity.ChatProviderEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code chat_provider} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link ChatProviderRepository}, like the offset and the conversation: the
 * bridge reads a choice, not a document.
 */
public interface ChatProviderDocumentRepository extends MongoRepository<ChatProviderEntity, String> {
}
