package capital.scalable.agent.cash.entity;

import java.time.Instant;
import java.time.LocalDateTime;

import org.bson.types.Decimal128;

import capital.scalable.agent.broker.entity.CachedTransaction;
import capital.scalable.agent.broker.entity.TransactionType;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One cash movement from the account's feed, stored as the broker reported it.
 *
 * <p>The broker's own {@code id} is the document id, so a row observed twice is an upsert. It
 * matters more here than elsewhere: a duplicated deposit inflates the one figure this record exists
 * to state.
 *
 * <p>No instrument, no quantity, no tax and no {@code enrichedAt}. A deposit has none of them, and
 * it is not an {@code EnrichableTransaction}, so it cannot reach a detail fetch that would have
 * nothing to return.
 *
 * <p>{@link #amount} keeps the broker's sign — withdrawals negative — and {@link #status} its
 * spelling, because settled and confirmed are the two answers every total has to distinguish.
 *
 * <p>Decimals are {@link Decimal128}, the wire type: a wrong-typed value fails the load rather than
 * being quietly converted.
 */
@Document(collection = CachedTransaction.COLLECTION)
public record CachedCashFlowEntity(

		/** The broker's transaction id. */
		@Id String id,

		LocalDateTime occurredAt,

		/** Always {@link TransactionType#CASH}; the compact constructor refuses anything else. */
		TransactionType type,

		/** DEPOSIT, WITHDRAWAL or a cash transfer — the broker's own cash type. */
		String kind,

		String status,

		/** The broker's description, which is what it wrote on the movement. */
		String name,

		String currency,

		Decimal128 amount,

		/** Last written, not first seen: a refetch rewrites the row whether or not it changed. */
		Instant lastSyncedAt) implements CachedTransaction {

	public CachedCashFlowEntity {
		// Checked, not assumed: a mislabelled row is invisible to the type-filtered query that
		// should have found it, and a missing deposit is a wrong answer rather than an error.
		if (type != TransactionType.CASH) {
			throw new IllegalArgumentException("a cash movement is a CASH transaction, not " + type);
		}
	}
}
