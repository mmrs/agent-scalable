package capital.scalable.agent.portfolio.entity;

import java.time.Instant;

import org.bson.types.Decimal128;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One open position as the broker reported it in the last cycle that read holdings.
 *
 * <p>One row per instrument, replaced each cycle and removed once the broker stops listing it, so
 * readers that must not ask the broker see exactly what the monitor saw. Nullable figures are
 * null where the broker gave none.
 */
@Document(PositionEntity.COLLECTION)
public record PositionEntity(

		@Id String isin,

		String name,

		String ticker,

		Decimal128 quantity,

		Decimal128 price,

		Decimal128 averageCost,

		/** The broker's own market value, when it stated one. */
		Decimal128 reportedValue,

		Decimal128 previousClose,

		String currency,

		boolean staleQuote,

		/** The cycle's instant. */
		Instant observedAt) {

	public static final String COLLECTION = "held_positions";
}
