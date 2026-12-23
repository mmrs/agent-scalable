package capital.scalable.agent.broker.entity;

import java.time.Instant;
import java.time.LocalDateTime;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One security transaction from a settled day, stored as the broker reported it.
 *
 * <p>The broker's own {@code id} is the document id, so writing the same transaction twice is an
 * upsert rather than a duplicate. Nothing derived from the other fields can serve: two real trades
 * may agree on all of them, and a derived id then collapses them into one.
 *
 * <p>{@link #occurredAt} is the only time kept. It answers both questions a calendar date was
 * carried for, and the date is exactly its {@code toLocalDate()}, so storing both invited drift.
 *
 * <p>It was {@code executedAt} until the store merged: the surviving name must fit a deposit.
 *
 * <p>Decimals are {@link Decimal128}, the wire type, for the reason {@code AlertStateEntity} gives:
 * a wrong-typed value fails the load instead of being quietly converted.
 */
@Document(collection = CachedTransaction.COLLECTION)
// The enrichment work list and the P&L's tax join filter on kind and the enrichment stamp, and
// both ran as collection scans. The work list carries occurredAt because its order decides which
// sales enrich first.
//
// Both lead with `type` now: the collection holds income and cash rows they must never see.
@CompoundIndex(name = "broker_transactions_enrichment_work",
		def = "{'type': 1, 'kind': 1, 'status': 1, 'enrichedAt': 1, 'occurredAt': 1}")
@CompoundIndex(name = "broker_transactions_enriched",
		def = "{'type': 1, 'kind': 1, 'enrichedAt': 1}")
public record CachedTradeEntity(

		/** The broker's transaction id. */
		@Id String id,

		@Indexed(name = "broker_transactions_occurred_at")
		LocalDateTime occurredAt,

		/** Always {@link TransactionType#SECURITY}; the compact constructor refuses anything else. */
		TransactionType type,

		String isin,

		String name,

		String kind,

		String status,

		boolean cancelled,

		Decimal128 quantity,

		Decimal128 amount,

		/** Null on every row cached before currency was read; never filled in from configuration. */
		String currency,

		/** Last written, not first seen: a refetch rewrites the row whether or not it changed. */
		Instant lastSyncedAt,

		/**
		 * Itemised at settlement from the broker's detail record; every field nullable, and null
		 * means unenriched — never zero, so a missing figure cannot pose as "no tax".
		 */
		Decimal128 taxTotal,

		Decimal128 capitalGainsTax,

		Decimal128 solidarityTax,

		Decimal128 churchTax,

		Decimal128 feeTotal,

		/** When the detail record was fetched; null marks the trade as still awaiting enrichment. */
		Instant enrichedAt,

		/** What one unit traded at, as the broker states it; null until its detail record is read. */
		Decimal128 averagePrice) implements EnrichableTransaction {

	public CachedTradeEntity {
		// Stored so queries need not enumerate kinds, checked so it cannot disagree with the record
		// carrying it. A wrong value fails construction rather than reaching a query that then
		// silently matches nothing.
		if (type != TransactionType.SECURITY) {
			throw new IllegalArgumentException(
					"a trade is a SECURITY transaction, not " + type);
		}
	}

	/** The same trade with the detail record's figures attached. */
	public CachedTradeEntity enriched(Decimal128 taxTotal, Decimal128 capitalGainsTax,
			Decimal128 solidarityTax, Decimal128 churchTax, Decimal128 feeTotal,
			Instant enrichedAt, Decimal128 averagePrice) {
		return new CachedTradeEntity(this.id, this.occurredAt, this.type, this.isin, this.name,
				this.kind, this.status, this.cancelled, this.quantity, this.amount, this.currency,
				this.lastSyncedAt, taxTotal, capitalGainsTax, solidarityTax, churchTax, feeTotal,
				enrichedAt, averagePrice);
	}
}
