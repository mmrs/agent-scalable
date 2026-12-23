package capital.scalable.agent.migration;

import capital.scalable.agent.portfolio.entity.PriceHourEntity;

import io.mongock.api.annotations.ChangeUnit;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Applies {@link PriceHourEntity}'s index: the read by time and the retention TTL in one. */
@ChangeUnit(id = "priceHourIndexes-052", order = "052", author = "system")
public class M052PriceHourIndexes extends AbstractCreateIndex<PriceHourEntity> {

	public M052PriceHourIndexes(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<PriceHourEntity> getDocumentClass() {
		return PriceHourEntity.class;
	}
}
