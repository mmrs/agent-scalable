package capital.scalable.agent.transactions.model;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One stored broker transaction as the console lists it: the stored figures only, nothing derived.
 *
 * @param tax the tax withheld or charged, where the detail record was read; null otherwise
 * @param fee the fees, where the detail record was read; null otherwise
 * @param gross income before withholding, where the detail record was read; null otherwise
 * @param price what one unit traded at, where the detail record was read; null otherwise
 * @param capitalGainsTax a trade's tax split, where the detail record itemised it; each null otherwise
 */
public record TransactionRow(String id, Instant occurredAt, String kind, String name, String isin,
		BigDecimal quantity, BigDecimal amount, String currency, String status, boolean cancelled,
		BigDecimal tax, BigDecimal fee, BigDecimal gross, BigDecimal price, BigDecimal capitalGainsTax,
		BigDecimal solidarityTax, BigDecimal churchTax) {
}
