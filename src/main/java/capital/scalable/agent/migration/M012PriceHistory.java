package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.portfolio.entity.PriceHistoryEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Applies {@link PriceHistoryEntity}'s indexes to the {@code price_history} collection.
 *
 * <p>No data migration: the collection starts empty by design. History begins the first time the
 * monitor runs after this ships, because the prices are the agent's own observations and there is
 * no backfill — see the change's design for why {@code broker chart} was rejected as a seed.
 *
 * <p>No unique index on {@code (isin, date)}, deliberately. The document id is
 * {@code <isin>|<date>}, so one row per instrument per day is guaranteed by the key itself — the
 * compound index here serves the range reads a window baseline makes.
 *
 * <p>No TTL either. These rows are irreplaceable: nothing can re-fetch a day the agent observed,
 * unlike {@code trade_history}, which ages out safely because the broker hands it back.
 *
 * <p>Any retention added later must exceed the longest window the report offers, or it silently
 * empties a column.
 */
@ChangeUnit(id = "priceHistory-012", order = "012", author = "system")
public class M012PriceHistory extends AbstractCreateIndex<PriceHistoryEntity> {

	public M012PriceHistory(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<PriceHistoryEntity> getDocumentClass() {
		return PriceHistoryEntity.class;
	}
}
