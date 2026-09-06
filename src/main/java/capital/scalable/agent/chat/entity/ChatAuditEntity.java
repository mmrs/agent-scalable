package capital.scalable.agent.chat.entity;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One chat exchange, as stored: the whole question and the whole answer.
 *
 * <p>Up to three records per exchange, correlated by {@code exchangeId}: a receipt the moment
 * the question arrives, a completion when the answer is produced.
 *
 * <p>A third is written only when the send then fails, carrying the delivery error, so the
 * transcript never reads as a delivered reply that was not.
 *
 * <p>A receipt with no completion beside it is a question the process never finished — the case a
 * single record written at the end loses entirely.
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

		/**
		 * The Claude session the exchange ran in — the id {@code claude --resume} takes, and the
		 * name of the CLI's own transcript file.
		 *
		 * <p>What makes several exchanges readable as one conversation: the session survives
		 * resumption unchanged, so every row sharing an id is a turn of the same context, and a
		 * new id is a context that started over.
		 *
		 * <p>On a receipt it is the session the question is about to be put to, so an exchange
		 * the process never finished is still placed; on a completion, the one the run reported.
		 *
		 * <p>Null where there is none to name: an unauthorised message, a run that never reached
		 * the model, a refused resume whose retry also failed, and pre-feature records.
		 */
		String sessionId,

		/**
		 * True when the answer lost its conversation — a refused resume answered fresh; false on
		 * a completion that kept it; null on receipts, unauthorised rows and pre-feature records.
		 */
		Boolean degraded,

		long durationMillis,

		Map<String, Object> usage,

		/**
		 * The tools the CLI refused the model during this exchange, by name. Empty on a clean
		 * run and on receipts; the reply names them too, but this is where they are searchable.
		 */
		List<String> refusals) {

	public static final String COLLECTION = "chat_audit";
}
