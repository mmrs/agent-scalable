package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.activity.entity.ActivityEventEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Creates {@code activity_events} with its indexes, for the console's Activity page. */
@ChangeUnit(id = "activityEvents-029", order = "029", author = "system")
public class M029ActivityEvents extends AbstractCreateIndex<ActivityEventEntity> {

	public M029ActivityEvents(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<ActivityEventEntity> getDocumentClass() {
		return ActivityEventEntity.class;
	}
}
