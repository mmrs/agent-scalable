package capital.scalable.agent.migration;

import java.util.List;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import org.bson.Document;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Lowers every cached trade status, the one spelling the enrichment work list matches.
 *
 * <p>Rows written before the normalisation carry the feed's own casing — "SETTLED" beside
 * "settled" — and a sale whose spelling the query misses is counted in gross P&amp;L yet never
 * enriched, silently.
 */
@ChangeUnit(id = "tradeHistoryStatusLowercase-010", order = "010", author = "system")
public class M010TradeHistoryStatusLowercase {

	private final MongoTemplate mongo;

	public M010TradeHistoryStatusLowercase(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void lowerStatuses() {
		this.mongo.getCollection("trade_history").updateMany(
				new Document("status", new Document("$type", "string")),
				List.of(new Document("$set",
						new Document("status", new Document("$toLower", "$status")))));
	}

	/** Nothing to undo: the original casing carried no meaning the lowered form loses. */
	@RollbackExecution
	public void rollback() {
	}
}
