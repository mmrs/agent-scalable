package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import capital.scalable.agent.broker.entity.SessionSightingEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Creates {@code session_sightings}, empty: the sign-in in use at the first deploy is first seen
 * then, which is when its countdown starts.
 */
@ChangeUnit(id = "sessionSightings-023", order = "023", author = "system")
public class M023SessionSightings {

	private final MongoTemplate mongo;

	public M023SessionSightings(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		if (!this.mongo.collectionExists(SessionSightingEntity.COLLECTION)) {
			this.mongo.createCollection(SessionSightingEntity.COLLECTION);
		}
	}

	@RollbackExecution
	public void rollback() {
		// Nothing. An empty collection left behind by a rolled-back jar changes nothing.
	}
}
