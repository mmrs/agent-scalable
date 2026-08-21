package capital.scalable.agent.broker.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * When the deep window was last reconciled against the broker.
 *
 * <p>One document, fixed id — the marker pattern the earnings refresh uses, and for the same
 * reason: a timer restarts with the process, a stamp in the database does not.
 */
@Document(collection = "trade_reconciliation")
public record ReconciliationStampEntity(

		@Id String id,

		Instant reconciledAt) {

	/** The one document this collection holds. */
	public static final String STAMP = "trade_history";
}
