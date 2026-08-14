package capital.scalable.agent.broker.model;

import java.time.LocalDateTime;

import capital.scalable.agent.engine.model.Trade;

/**
 * One transaction as the broker reported it, before it is reduced to what the ledger consumes.
 *
 * <p>{@link Trade} carries a date and nothing else about when or which — enough for the engine,
 * and not enough to write down. Two facts are lost by storing that alone, and both were learned
 * the hard way on 13.08.2026:
 *
 * <ul>
 * <li>{@code at} is the full timestamp {@code sorted()} orders by. FIFO pairs a sale against the
 * oldest open buy, so a same-day pair restored in the wrong order reports the sale unmatched.
 * <li>{@code txId} is the broker's own identity. Two real trades can agree on every other field —
 * a position bought in equal tranches — so anything derived from those collapses them.
 * </ul>
 *
 * <p>{@code status} and {@code cancelled} are carried so the record says why it was kept, rather
 * than only that it was: a stored row that cannot be re-judged has to be trusted blindly.
 */
public record ObservedTrade(
		Trade trade,
		LocalDateTime at,
		String txId,
		String status,
		boolean cancelled) {
}
