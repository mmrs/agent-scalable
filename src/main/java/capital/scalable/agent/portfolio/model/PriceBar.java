package capital.scalable.agent.portfolio.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One stored trading day, as the rest of the agent reads it.
 *
 * <p>The entity's shape without the wire types: callers work in {@link BigDecimal} and never see
 * {@code Decimal128}, and the anomaly arrives as an enum rather than a string.
 *
 * @param anomaly null when the day held nothing unusual, which is almost every day
 */
public record PriceBar(
		String isin,
		LocalDate date,
		BigDecimal open,
		BigDecimal high,
		BigDecimal low,
		BigDecimal close,
		String currency,
		PriceAnomaly anomaly,
		BigDecimal ratio,
		PriceSource source,
		String seededFrom) {

	/** A seeded day carries a close and nothing else — the chart series has no high or low. */
	public boolean isSeeded() {
		return this.source == PriceSource.CHART;
	}

	public boolean isSuspectedSplit() {
		return this.anomaly == PriceAnomaly.SUSPECTED_SPLIT;
	}
}
