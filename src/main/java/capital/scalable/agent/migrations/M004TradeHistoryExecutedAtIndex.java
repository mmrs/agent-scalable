package capital.scalable.agent.migrations;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.broker.entity.CachedTradeEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Re-applies {@link CachedTradeEntity}'s indexes after the day column was dropped.
 *
 * <p>Needed because M003 has already run: a change unit executes once, so an index annotation that
 * changes afterwards is passed over silently — the entity would declare an {@code executedAt}
 * index no database ever gains.
 *
 * <p>The old day index is left behind: a stray index on an ignored field costs bytes, while
 * dropping one by hand invites dropping the wrong one.
 */
@ChangeUnit(id = "tradeHistoryExecutedAtIndex-004", order = "004", author = "system")
public class M004TradeHistoryExecutedAtIndex extends AbstractCreateIndex<CachedTradeEntity> {

	public M004TradeHistoryExecutedAtIndex(MongoTemplate mongoTemplate) {
		super(mongoTemplate);
	}

	@Override
	protected Class<CachedTradeEntity> getDocumentClass() {
		return CachedTradeEntity.class;
	}
}
