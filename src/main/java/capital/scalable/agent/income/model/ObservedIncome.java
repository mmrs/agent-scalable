package capital.scalable.agent.income.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One income record as the broker reported it, before it is stored.
 *
 * <p>The counterpart of {@code ObservedTrade}, and separate for the same reason the collections
 * are: an income record has no quantity, no side and no four-way tax itemisation, so a shared type
 * would be one where most fields are null for most rows.
 *
 * <p>{@code amount} is what reached the account. What was withheld to get there is not in the feed
 * at all — it takes the detail record, which is what enrichment fetches.
 *
 * @param relatedIsin the instrument that paid it, or null. Interest and tax returns carry none, and
 *     a guessed one would attribute income to a holding that never paid it.
 */
public record ObservedIncome(
		String txId,
		LocalDateTime at,
		IncomeKind kind,
		String status,
		String relatedIsin,
		String name,
		String currency,
		BigDecimal amount) {
}
