package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.chat.entity.ChatAuditEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Applies {@link ChatAuditEntity}'s TTL index, which bounds how long the chat transcript is kept.
 */
@ChangeUnit(id = "chatAuditIndexes-005", order = "005", author = "system")
public class M005ChatAuditIndexes extends AbstractCreateIndex<ChatAuditEntity> {

	public M005ChatAuditIndexes(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<ChatAuditEntity> getDocumentClass() {
		return ChatAuditEntity.class;
	}
}
