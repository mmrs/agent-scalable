package capital.scalable.agent.market.entity;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One symbol's reported quarters as the provider's per-symbol endpoint gave them.
 *
 * <p>What a calendar actual is checked against. Quarters are merged in by period, so the record
 * grows past the four the provider returns at once.
 *
 * <p>No TTL: one small document per followed symbol.
 */
@Document(EarningsHistoryEntity.COLLECTION)
public record EarningsHistoryEntity(

		/** The market-data symbol. */
		@Id String symbol,

		String isin,

		List<Quarter> quarters,

		/** When the provider was last asked, so a report is asked about once. */
		Instant fetchedAt) {

	public static final String COLLECTION = "earnings_history";

	/** One quarter, by its end date. */
	public record Quarter(LocalDate period, Decimal128 estimate, Decimal128 actual) {
	}
}
