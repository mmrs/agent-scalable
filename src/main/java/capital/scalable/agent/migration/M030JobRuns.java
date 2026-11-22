package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.jobs.entity.JobRunEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Creates {@code job_runs} with its indexes: by job and start, and the TTL that ends each run. */
@ChangeUnit(id = "jobRuns-030", order = "030", author = "system")
public class M030JobRuns extends AbstractCreateIndex<JobRunEntity> {

	public M030JobRuns(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<JobRunEntity> getDocumentClass() {
		return JobRunEntity.class;
	}
}
