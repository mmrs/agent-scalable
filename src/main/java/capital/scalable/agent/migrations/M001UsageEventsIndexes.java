package capital.scalable.agent.migrations;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.usage.entity.UsageEventEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Applies {@link UsageEventEntity}'s declared indexes: the TTL that bounds the journal, and the
 * day+kind index its reads use.
 */
@ChangeUnit(id = "usageEventsIndexes-001", order = "001", author = "system")
public class M001UsageEventsIndexes extends AbstractCreateIndex<UsageEventEntity> {

	public M001UsageEventsIndexes(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<UsageEventEntity> getDocumentClass() {
		return UsageEventEntity.class;
	}
}
