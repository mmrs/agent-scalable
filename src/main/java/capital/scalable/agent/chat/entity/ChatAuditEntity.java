package capital.scalable.agent.chat.entity;

import java.time.Instant;
import java.util.Map;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One chat exchange, as stored: the whole question and the whole answer.
 *
 * <p>Two records per exchange, correlated by {@code exchangeId}: one written the moment the
 * question arrives, one when the answer has been delivered.
 *
 * <p>A receipt with no completion beside it is a question the process never finished — the case a
 * single record written at the end loses entirely.
 *
 * <p>Nothing here says whether the reply arrived: both records are written before the send, so
 * that outcome is the operational log's, which warns on a refused or partial delivery.
 *
 * <p>Expires on {@code agent.chat.audit-retention}, declared here and applied by migration M005.
 * Bounded because it holds the fullest text the agent stores — every question about a real account
 * and every answer given — so a transcript nobody reads should not be kept for ever.
 */
@Document(collection = ChatAuditEntity.COLLECTION)
public record ChatAuditEntity(

		@Id String id,

		/** Shared by the two records of one exchange: the question, and what came back. */
		String exchangeId,

		@Indexed(name = "chat_audit_ttl", expireAfter = "${agent.chat.audit-retention}")
		Instant at,

		String backend,

		String model,

		boolean redacted,

		boolean authorised,

		String chatId,

		String question,

		String answer,

		String mode,

		String error,

		long durationMillis,

		Map<String, Object> usage) {

	public static final String COLLECTION = "chat_audit";
}
