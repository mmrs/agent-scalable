package capital.scalable.agent.broker.entity;

import java.time.Instant;
import java.time.LocalDateTime;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One transaction from a settled day, stored as the broker reported it.
 *
 * <p>The broker's own {@code id} is the document id, so writing the same transaction twice is an
 * upsert rather than a duplicate. Nothing derived from the other fields can serve: two real trades
 * may agree on all of them, and a derived id lost 25 sales from a 700-sale ledger on 13.08.2026.
 *
 * <p>{@link #executedAt} is the only time kept. It answers both questions a calendar date was
 * carried for — which window a trade falls in, and how two trades on one day order against each
 * other — and the date is exactly its {@code toLocalDate()}, so storing both invited them to differ.
 *
 * <p>Decimals are {@link Decimal128}, the wire type, for the reason {@code AlertStateEntity} gives:
 * a wrong-typed value fails the load instead of being quietly converted.
 */
@Document(collection = "trade_history")
// The enrichment work list and the P&L's tax join both filter on kind and the enrichment stamp,
// and both ran as collection scans over 1,447 rows. The work-list index carries executedAt too,
// because that query's ordering is what decides which sales are enriched first.
@CompoundIndex(name = "trade_history_enrichment_work",
		def = "{'kind': 1, 'status': 1, 'enrichedAt': 1, 'executedAt': 1}")
@CompoundIndex(name = "trade_history_enriched", def = "{'kind': 1, 'enrichedAt': 1}")
public record CachedTradeEntity(

		/** The broker's transaction id. */
		@Id String id,

		@Indexed(name = "trade_history_executed_at")
		LocalDateTime executedAt,

		String isin,

		String name,

		String kind,

		String status,

		boolean cancelled,

		Decimal128 quantity,

		Decimal128 amount,

		/** When this row was written, so a stale cache can be rebuilt rather than trusted forever. */
		Instant cachedAt,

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
		Instant enrichedAt) {

	/** The same trade with the detail record's figures attached. */
	public CachedTradeEntity enriched(Decimal128 taxTotal, Decimal128 capitalGainsTax,
			Decimal128 solidarityTax, Decimal128 churchTax, Decimal128 feeTotal,
			Instant enrichedAt) {
		return new CachedTradeEntity(this.id, this.executedAt, this.isin, this.name, this.kind,
				this.status, this.cancelled, this.quantity, this.amount, this.cachedAt,
				taxTotal, capitalGainsTax, solidarityTax, churchTax, feeTotal, enrichedAt);
	}
}
