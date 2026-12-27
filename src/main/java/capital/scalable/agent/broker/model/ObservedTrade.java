package capital.scalable.agent.broker.model;

import java.time.LocalDateTime;
import java.util.Comparator;

import capital.scalable.agent.engine.model.Trade;

/**
 * One transaction as the broker reported it, before it is reduced to what the ledger consumes.
 *
 * <p>{@link Trade} carries a date and nothing else about when or which — enough for the engine,
 * and not enough to write down. Two facts are lost by storing that alone:
 *
 * <ul>
 * <li>{@code at} is the full timestamp {@link #LEDGER_ORDER} orders by. FIFO pairs a sale against the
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
		boolean cancelled,

		/**
		 * The currency the broker reported, or null where it reported none.
		 *
		 * <p>On the observation rather than on {@code Trade}: the engine and the FIFO ledger are
		 * single-currency by construction, and a figure they cannot total is kept out of them
		 * rather than handed in to be checked.
		 */
		String currency) {

	/**
	 * The order the FIFO ledger reads trades in: full timestamp, then buys before sells, then id.
	 * Two date-only records of a same-day round trip both land on midnight, and breaking that tie by
	 * id alone lets the sell sort first, which FIFO reads as a sale with no lot to consume.
	 */
	public static final Comparator<ObservedTrade> LEDGER_ORDER = Comparator.comparing(ObservedTrade::at)
			.thenComparing(observed -> observed.trade().kind() == Trade.Kind.SELL ? 1 : 0)
			.thenComparing(ObservedTrade::txId);

	/**
	 * The same observation with no currency stated.
	 *
	 * <p>For a caller that genuinely observed none — a feed row without the field, or a trade built
	 * by hand. Null is the honest value: it means never observed, not "the account's".
	 */
	public ObservedTrade(Trade trade, LocalDateTime at, String txId, String status,
			boolean cancelled) {
		this(trade, at, txId, status, cancelled, null);
	}
}
