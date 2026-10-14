package capital.scalable.agent.broker.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * When the agent first saw one broker sign-in, and whether it has been reminded about its end.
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
		Instant remindedAt) {

	public static final String COLLECTION = "session_sightings";

	public SessionSightingEntity reminded(Instant at) {
		return new SessionSightingEntity(this.id, this.firstSeenAt, at);
	}
}
