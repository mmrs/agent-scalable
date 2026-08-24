package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.broker.entity.CachedTradeEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Applies {@link CachedTradeEntity}'s enrichment indexes.
 *
 * <p>The collection carried one index, on {@code executedAt}, so the enrichment work list and the
 * P&amp;L's tax join both scanned every row on every tick and every report.
 */
@ChangeUnit(id = "tradeHistoryEnrichmentIndexes-014", order = "014", author = "system")
public class M014TradeHistoryEnrichmentIndexes extends AbstractCreateIndex<CachedTradeEntity> {

	public M014TradeHistoryEnrichmentIndexes(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<CachedTradeEntity> getDocumentClass() {
		return CachedTradeEntity.class;
	}
}
