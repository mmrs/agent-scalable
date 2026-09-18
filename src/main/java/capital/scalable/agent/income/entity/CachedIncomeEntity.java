package capital.scalable.agent.income.entity;

import java.time.Instant;
import java.time.LocalDateTime;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import capital.scalable.agent.broker.entity.CachedTransaction;
import capital.scalable.agent.broker.entity.EnrichableTransaction;
import capital.scalable.agent.broker.entity.TransactionType;

/**
 * One income record from the account's cash feed, stored as the broker reported it.
 *
 * <p>The broker's own {@code id} is the document id, so writing the same record twice is an upsert
 * rather than a duplicate — the reason {@code CachedTradeEntity} gives.
 *
 * <p>It applies here with less margin: a duplicated distribution inflates a withheld total whose
 * whole purpose is to be reconciled against the broker's own display.
 *
 * <p>{@link #occurredAt} is UTC wall time off the one clock, the same thing the broker's timestamps
 * are, so the two compare. Income is stamped at midnight of its event date rather than at an hour.
 * Its index lives on {@code CachedTradeEntity}, which declares the one this collection needs.
 *
 * <p>Tax here is a <em>single</em> figure, unlike a trade's four. The broker does not itemise a cash
 * record into capital-gains, solidarity and church tax, and a shape with three empty slots would
 * read as a record whose church tax happened to be missing.
 *
 * <p>Net is deliberately not stored. It is {@link #amount}, which the broker credits directly; a
 * stored copy is one more figure to disagree with the other two after a correction.
 *
 * <p>Decimals are {@link Decimal128}, the wire type, for the reason {@code AlertStateEntity} gives:
 * a wrong-typed value fails the load instead of being quietly converted.
 */
@Document(collection = CachedTransaction.COLLECTION)
public record CachedIncomeEntity(

		/** The broker's transaction id. */
		@Id String id,

		LocalDateTime occurredAt,

		/** Always {@link TransactionType#CASH}; the compact constructor refuses anything else. */
		TransactionType type,

		/** DISTRIBUTION, INTEREST, TAX or TAX_RETURN — the broker's own cash type. */
		String kind,

		String status,

		/** The instrument that paid it, or null: interest and tax returns have none. */
		String relatedIsin,

		/** The broker's description. Empty on interest, which names nothing. */
		String name,

		String currency,

		/** What reached the account — net of whatever was withheld. */
		Decimal128 amount,

		/** Last written, not first seen: a refetch rewrites the row whether or not it changed. */
		Instant lastSyncedAt,

		/**
		 * Before withholding, from the detail record; null means unenriched — never zero, so a
		 * missing figure cannot pose as "nothing was withheld".
		 */
		Decimal128 grossAmount,

		Decimal128 taxAmount,

		/** When the detail record was fetched; null marks the record as awaiting enrichment. */
		@Indexed(name = "broker_transactions_enriched_at")
		Instant enrichedAt) implements EnrichableTransaction {

	public CachedIncomeEntity {
		// Checked, not assumed: the collection now holds security rows too, and a mislabelled
		// record would be invisible to the type-filtered query that should have found it.
		if (type != TransactionType.CASH) {
			throw new IllegalArgumentException("income is a CASH transaction, not " + type);
		}
	}

	/** The same record with the detail record's figures attached. */
	public CachedIncomeEntity enriched(Decimal128 grossAmount, Decimal128 taxAmount,
			Instant enrichedAt) {
		return new CachedIncomeEntity(this.id, this.occurredAt, this.type, this.kind, this.status,
				this.relatedIsin, this.name, this.currency, this.amount, this.lastSyncedAt,
				grossAmount, taxAmount, enrichedAt);
	}
}
