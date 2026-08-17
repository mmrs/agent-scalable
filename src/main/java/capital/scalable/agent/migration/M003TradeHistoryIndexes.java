package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.broker.entity.CachedTradeEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Applies {@link CachedTradeEntity}'s indexes as they stood at 003 — then a day index, which the
 * entity has since retired along with its day column; M004 records the {@code executedAt} index
 * that replaced it. Resolution reads the entity, so a fresh database gets the current shape.
 *
 * <p>No TTL, deliberately. This collection is a cache bounded by
 * {@code agent.broker.history-cache} rather than by expiry, and a document vanishing underneath a
 * half-read history would leave a sale unmatched rather than merely slow.
 */
@ChangeUnit(id = "tradeHistoryIndexes-003", order = "003", author = "system")
public class M003TradeHistoryIndexes extends AbstractCreateIndex<CachedTradeEntity> {

	public M003TradeHistoryIndexes(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<CachedTradeEntity> getDocumentClass() {
		return CachedTradeEntity.class;
	}
}
