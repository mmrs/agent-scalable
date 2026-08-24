package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.income.entity.CachedIncomeEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Applies {@link CachedIncomeEntity}'s indexes: the event time the reconciliation window reads, and
 * the enrichment stamp the work list filters on.
 */
@ChangeUnit(id = "incomeHistory-013", order = "013", author = "system")
public class M013IncomeHistory extends AbstractCreateIndex<CachedIncomeEntity> {

	public M013IncomeHistory(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<CachedIncomeEntity> getDocumentClass() {
		return CachedIncomeEntity.class;
	}
}
