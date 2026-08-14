package capital.scalable.agent.migrations;

import io.mongock.api.annotations.ChangeUnit;

import capital.scalable.agent.broker.entity.CachedTradeEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Applies {@link CachedTradeEntity}'s day index.
 *
 * <p>Every read is "everything on or before this day" and every write replaces whole days, so the
 * day is the only thing ever queried on — and without the index both become collection scans that
 * grow with the account's whole history.
 *
 * <p>No TTL, deliberately. This collection is a cache of immutable days, bounded by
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
