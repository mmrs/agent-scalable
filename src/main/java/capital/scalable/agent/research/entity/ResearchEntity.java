package capital.scalable.agent.research.entity;

import java.time.Instant;

import capital.scalable.agent.research.model.ResearchKind;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One run of a model-backed brief: what it found, and who produced it. A failed run is a row of its
 * own with its reason, never an empty record posing as a result.
 *
 * <p>{@code findings} is the structured text the run supplied, as JSON; figures beside it are read
 * from the stores when a page is opened, never taken from here. Expires on
 * {@code agent.research.retention}.
 */
@Document(ResearchEntity.COLLECTION)
@CompoundIndex(name = "research_kind_produced", def = "{'kind': 1, 'producedAt': -1}")
public record ResearchEntity(

		@Id String id,

		ResearchKind kind,

		/** The civil date this run covers, {@code yyyy-MM-dd}. */
		String day,

		@Indexed(name = "research_ttl", expireAfter = "${agent.research.retention}")
		Instant producedAt,

		/** OK or FAILED. */
		String status,

		/** Why a run failed; null otherwise. */
		String reason,

		/** Null for a run nobody scheduled, such as one asked for in a Claude Code session. */
		String provider,

		String model,

		String effort,

		String sessionMode,

		String agentMode,

		/** When the session mode was last checked, for the stamp on the page. */
		Instant sessionCheckedAt,

		String findings) {

	public static final String COLLECTION = "research";

	public static final String OK = "OK";

	public static final String FAILED = "FAILED";

	public boolean failed() {
		return FAILED.equals(this.status);
	}

	public ResearchEntity withProvenance(String provider, String model, String effort) {
		return new ResearchEntity(this.id, this.kind, this.day, this.producedAt, this.status, this.reason,
				provider, model, effort, this.sessionMode, this.agentMode, this.sessionCheckedAt,
				this.findings);
	}
}
