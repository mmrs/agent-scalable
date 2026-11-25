package capital.scalable.agent.portfolio.entity;

import java.time.Instant;

import org.bson.types.Decimal128;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * The account's total and cash on one day, from one source.
 *
 * <p>Keyed by day and source, so a reconstruction never overwrites what the broker itself stated
 * and the two can be compared on the days both exist.
 */
@Document(AccountValueEntity.COLLECTION)
public record AccountValueEntity(

		/** {@code yyyy-MM-dd/SOURCE}. */
		@Id String id,

		/** The civil day, {@code yyyy-MM-dd}, in the market's zone. */
		String date,

		Source source,

		String currency,

		/** The broker's total, cash included; for a reconstruction, priced holdings plus cash. */
		Decimal128 total,

		/** Null where the source did not state it. */
		Decimal128 cash,

		/** When the figure was true: the cycle's instant, a report's generation, or the day's end. */
		Instant observedAt,

		/** What a reader may need: the report file, or what a reconstruction left out. */
		String note) {

	public static final String COLLECTION = "account_value_history";

	/** Where a day's figure came from, most trusted first. */
	public enum Source {
		/** The broker's own total, as the day's last monitor cycle read it. */
		OBSERVED,
		/** The broker's own total, as an archived report printed it. */
		REPORT,
		/** Holdings from the trade history at stored closing prices, plus cash rebuilt from flows. */
		RECONSTRUCTED
	}

	public static String idOf(String date, Source source) {
		return date + "/" + source.name();
	}
}
