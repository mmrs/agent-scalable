package capital.scalable.agent.ingest.entity;

import java.time.Instant;
import java.util.Objects;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import capital.scalable.agent.ingest.model.IngestDataset;

/**
 * How fresh one dataset's stored copy is. A failure sets the error and leaves
 * {@code lastSuccess}, and the data it vouches for, as they were.
 */
@Document(IngestStateEntity.COLLECTION)
public record IngestStateEntity(

		@Id IngestDataset dataset,

		Instant lastAttempt,

		Instant lastSuccess,

		String lastError,

		Instant lastErrorAt) {

	public static final String COLLECTION = "ingest_state";

	public static IngestStateEntity none(IngestDataset dataset) {
		return new IngestStateEntity(dataset, null, null, null, null);
	}

	public IngestStateEntity attempted(Instant at) {
		return new IngestStateEntity(this.dataset, at, this.lastSuccess, this.lastError, this.lastErrorAt);
	}

	public IngestStateEntity succeeded(Instant at) {
		return new IngestStateEntity(this.dataset, this.lastAttempt, at, this.lastError, this.lastErrorAt);
	}

	public IngestStateEntity failed(Instant at, String error) {
		return new IngestStateEntity(this.dataset, this.lastAttempt, this.lastSuccess, error, at);
	}

	/** Whether the newest outcome is an error, not an older one a later success outlived. */
	public boolean failing() {
		return Objects.nonNull(this.lastErrorAt)
				&& (Objects.isNull(this.lastSuccess) || this.lastErrorAt.isAfter(this.lastSuccess));
	}
}
