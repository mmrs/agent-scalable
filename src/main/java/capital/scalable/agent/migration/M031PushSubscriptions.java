package capital.scalable.agent.migration;

import capital.scalable.agent.push.entity.PushSubscriptionEntity;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Creates {@code push_subscriptions}: the browsers that asked for notifications. */
@ChangeUnit(id = "pushSubscriptions-031", order = "031", author = "system")
public class M031PushSubscriptions {

	private final MongoTemplate mongo;

	public M031PushSubscriptions(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		if (!this.mongo.collectionExists(PushSubscriptionEntity.COLLECTION)) {
			this.mongo.createCollection(PushSubscriptionEntity.COLLECTION);
		}
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an empty collection changes nothing for a jar that does not read it.
	}
}
