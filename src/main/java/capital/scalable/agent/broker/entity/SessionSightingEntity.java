package capital.scalable.agent.broker.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * When the agent first saw one broker sign-in, what mode it declared, and whether it has been
 * reminded about its end.
 *
 * <p>Keyed by a one-way fingerprint of the session's id, never by the id or a token. Kept across
 * restarts, so neither the countdown nor the reminder starts again at a deploy.
 */
@Document(SessionSightingEntity.COLLECTION)
public record SessionSightingEntity(

		/** The fingerprint from {@code SessionFileModeService.sessionFingerprint()}. */
		@Id String id,

		Instant firstSeenAt,

		/** Null until the reminder for this sign-in went out. */
		Instant remindedAt,

		/** The mode the session file declared, lower-cased; empty when it declared none, null before it was read. */
		String mode,

		/** Whether that mode is the read-only one; null before it was read. */
		Boolean readOnly,

		/** When the session file was first found without this sign-in; null while it holds it. */
		Instant endedAt) {

	public static final String COLLECTION = "session_sightings";

	public SessionSightingEntity(String id, Instant firstSeenAt, Instant remindedAt) {
		this(id, firstSeenAt, remindedAt, null, null, null);
	}

	public SessionSightingEntity reminded(Instant at) {
		return new SessionSightingEntity(this.id, this.firstSeenAt, at, this.mode, this.readOnly, this.endedAt);
	}

	/** As declared now, and current again. */
	public SessionSightingEntity declared(String declaredMode, boolean declaredReadOnly) {
		return new SessionSightingEntity(this.id, this.firstSeenAt, this.remindedAt, declaredMode,
				declaredReadOnly, null);
	}

	public SessionSightingEntity ended(Instant at) {
		return new SessionSightingEntity(this.id, this.firstSeenAt, this.remindedAt, this.mode, this.readOnly, at);
	}
}
