package capital.scalable.agent.portfolio.entity;

import java.time.Instant;
import java.util.Map;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Every price one monitor cycle saw, by ISIN, for the console's 24-hour and one-week charts.
 *
 * <p>One row a cycle rather than one a name, so a minute costs one small write. It expires on
 * {@code agent.prices.tick-retention}; {@link PriceHistoryEntity} keeps the day's bar for good.
 */
@Document(collection = PriceTickEntity.COLLECTION)
public record PriceTickEntity(

		/** The instant observed, so the same cycle written twice is one row. */
		@Id String id,

		@Indexed(name = "price_ticks_ttl", expireAfter = "${agent.prices.tick-retention}")
		Instant at,

		Map<String, Decimal128> prices) {

	public static final String COLLECTION = "price_ticks";
}
