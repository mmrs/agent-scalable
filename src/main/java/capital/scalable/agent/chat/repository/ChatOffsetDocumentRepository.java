package capital.scalable.agent.chat.repository;

import capital.scalable.agent.chat.entity.ChatOffsetEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code chat_offset} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link ChatOffsetRepository} rather than injected directly: this bean exists
 * only when a database does, and the bridge must run without one.
 */
public interface ChatOffsetDocumentRepository extends MongoRepository<ChatOffsetEntity, String> {
}
