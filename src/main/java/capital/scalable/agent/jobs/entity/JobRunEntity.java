package capital.scalable.agent.jobs.entity;

import java.time.Instant;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One run of a scheduled job, kept so the Jobs page survives a restart.
 *
 * @param job the job's qualified class and method, which names it across restarts
 * @param outcome ok, warn when the run logged a warning, error when it threw
 * @param logs the warnings and errors the run logged, the first few only
 */
@Document(JobRunEntity.COLLECTION)
@CompoundIndex(name = "job_runs_job_start", def = "{'job': 1, 'start': -1}")
public record JobRunEntity(

		@Id String id,

		String job,

		@Indexed(name = "job_runs_start")
		Instant start,

		long tookMillis,

		String outcome,

		String note,

		List<LogLine> logs,

		@Indexed(name = "job_runs_ttl", expireAfter = "0s")
		Instant expiresAt) {

	public static final String COLLECTION = "job_runs";

	/** A warning or error a run logged. */
	public record LogLine(Instant at, String level, String message) {
	}
}
