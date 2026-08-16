package capital.scalable.agent.chat.repository;

import capital.scalable.agent.chat.entity.ChatAuditEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code chat_audit} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link ChatAuditRepository} rather than injected directly: this bean exists
 * only when a database does, and the bridge must run without one.
 */
public interface ChatAuditDocumentRepository extends MongoRepository<ChatAuditEntity, String> {
}
