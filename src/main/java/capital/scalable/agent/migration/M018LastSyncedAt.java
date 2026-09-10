package capital.scalable.agent.migration;

import java.util.List;
import java.util.Map;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

/**
 * Renames {@code cachedAt} to {@code lastSyncedAt} in {@code trade_history} and
 * {@code income_history}.
 *
 * <p>The old name read as a first-seen time, which it never was: a row inside the refetch window is
 * rewritten every sync, so the stamp moved on ticks that changed nothing.
 */
@Slf4j
@ChangeUnit(id = "lastSyncedAt-018", order = "018", author = "system")
public class M018LastSyncedAt {

	private static final List<String> COLLECTIONS = List.of("trade_history", "income_history");

	private final MongoTemplate mongo;

	public M018LastSyncedAt(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void rename() {
		rename("cachedAt", "lastSyncedAt");
	}

	@RollbackExecution
	public void rollback() {
		rename("lastSyncedAt", "cachedAt");
	}

	private void rename(String from, String to) {
		for (String collection : COLLECTIONS) {
			long renamed = this.mongo.updateMulti(
					Query.query(Criteria.where(from).exists(true)),
					new Update().rename(from, to), collection).getModifiedCount();
			log.info("{}.{} renamed to {}: {} row(s).", collection, from, to, renamed);
		}
	}

}
