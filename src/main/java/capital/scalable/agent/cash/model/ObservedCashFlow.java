package capital.scalable.agent.cash.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One cash movement as the broker reported it, before it is stored.
 *
 * <p>The counterpart of {@code ObservedIncome}, and separate for the reason the collections once
 * were: a deposit has no instrument, no quantity and no tax at all, so a shared type would be one
 * where most fields are null for most rows.
 *
 * @param amount signed as the broker signs it — withdrawals arrive negative. Kept that way so a
 *     net is a sum and an in/out split is a partition, with nothing re-deriving a sign the feed
 *     already stated
 * @param status the broker's own, verbatim. {@code SETTLED} and {@code CONFIRMED} are different
 *     facts and every total says which it is on
 * @param description what the broker wrote on it — "Sent from Revolut". Not an instrument name;
 *     a cash movement names none
 */
public record ObservedCashFlow(
		String txId,
		LocalDateTime at,
		CashFlowKind kind,
		String status,
		String description,
		String currency,
		BigDecimal amount) {
}
