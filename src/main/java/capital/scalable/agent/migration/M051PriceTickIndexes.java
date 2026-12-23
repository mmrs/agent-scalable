package capital.scalable.agent.migration;

import capital.scalable.agent.portfolio.entity.PriceTickEntity;

import io.mongock.api.annotations.ChangeUnit;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Applies {@link PriceTickEntity}'s index: the read by time and the retention TTL in one. */
@ChangeUnit(id = "priceTickIndexes-051", order = "051", author = "system")
public class M051PriceTickIndexes extends AbstractCreateIndex<PriceTickEntity> {

	public M051PriceTickIndexes(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<PriceTickEntity> getDocumentClass() {
		return PriceTickEntity.class;
	}
}
