package capital.scalable.agent.ingest.entity;

import java.time.Instant;

import capital.scalable.agent.broker.model.SessionMode;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * The CLI session's mode as last checked, with when. Readers state it with that time and never
 * claim READ-ONLY from an empty store.
 */
@Document(SessionStateEntity.COLLECTION)
public record SessionStateEntity(

		@Id String id,

		SessionMode mode,

		String subject,

		String detail,

		Instant checkedAt) {

	public static final String COLLECTION = "session_state";

	public static final String CURRENT = "current";
}
