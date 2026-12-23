package capital.scalable.agent.portfolio.entity;

import java.time.Instant;
import java.util.Map;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * The last prices seen in each hour, by ISIN, for the console's one-month chart: {@link PriceTickEntity}'s
 * row, one an hour and kept longer. It expires on {@code agent.prices.hour-retention}.
 */
@Document(collection = PriceHourEntity.COLLECTION)
public record PriceHourEntity(

		/** The hour's start, so each cycle in it replaces the one before. */
		@Id String id,

		@Indexed(name = "price_hours_ttl", expireAfter = "${agent.prices.hour-retention}")
		Instant at,

		Map<String, Decimal128> prices) {

	public static final String COLLECTION = "price_hours";
}
