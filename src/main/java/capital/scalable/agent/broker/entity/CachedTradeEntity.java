package capital.scalable.agent.broker.entity;

import java.time.Instant;
import java.time.LocalDateTime;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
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
		Instant cachedAt) {
}
