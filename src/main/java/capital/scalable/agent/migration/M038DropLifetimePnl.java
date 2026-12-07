package capital.scalable.agent.migration;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.portfolio.entity.AccountValueEntity;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Drops {@code lifetime_pnl}, which M036 made for the projection's single early day and nothing has
 * written since M037 moved that job to {@code account_value_history}.
 *
 * <p>Refuses while it holds a document and the history holds none: the history is where those days
 * live now, and an empty one means the move never happened.
 */
@Slf4j
@ChangeUnit(id = "dropLifetimePnl-038", order = "038", author = "system")
public class M038DropLifetimePnl {

	private static final String COLLECTION = "lifetime_pnl";

	private final MongoTemplate mongo;

	public M038DropLifetimePnl(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void drop() {
		long held = this.mongo.getCollection(COLLECTION).countDocuments();
		long history = this.mongo.getCollection(AccountValueEntity.COLLECTION).countDocuments();
		if (held > 0 && history == 0) {
			throw new IllegalStateException("M038 refuses: %s holds %d document(s) and %s is empty."
					.formatted(COLLECTION, held, AccountValueEntity.COLLECTION));
		}
		this.mongo.getCollection(COLLECTION).drop();
		log.info("M038 dropped {} ({} document(s)); {} holds {}.", COLLECTION, held,
				AccountValueEntity.COLLECTION, history);
	}

	/** Nothing: the documents are gone, and the history already carries those days. */
	@RollbackExecution
	public void rollback() {
	}
}
