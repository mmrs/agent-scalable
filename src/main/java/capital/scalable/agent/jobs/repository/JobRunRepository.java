package capital.scalable.agent.jobs.repository;

import java.time.Instant;
import java.util.List;

import org.springframework.data.mongodb.repository.MongoRepository;

import capital.scalable.agent.jobs.entity.JobRunEntity;

/** The {@code job_runs} collection. */
public interface JobRunRepository extends MongoRepository<JobRunEntity, String> {

	List<JobRunEntity> findTop10ByJobOrderByStartDesc(String job);

	List<JobRunEntity> findByStartAfterOrderByStartDesc(Instant after);
}
