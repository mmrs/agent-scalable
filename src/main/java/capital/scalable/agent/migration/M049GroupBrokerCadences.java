package capital.scalable.agent.migration;

import java.util.Map;
import java.util.Objects;

import org.bson.Document;

import capital.scalable.agent.config.SettingsStore;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOptions;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Moves the two broker cadences that kept older names under {@code agent.ingest}, beside the
 * session's, so every broker read is set in one place. A stored value replaces the default the
 * seed has already inserted under the new name; the old documents are removed.
 */
@ChangeUnit(id = "groupBrokerCadences-049", order = "049", author = "system")
public class M049GroupBrokerCadences {

	static final Map<String, String> MOVED = Map.of(
			"agent.monitor.cron", "agent.ingest.snapshot.cron",
			"agent.broker.history-sync-cron", "agent.ingest.transactions.cron");

	private final MongoTemplate mongo;

	public M049GroupBrokerCadences(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		MongoCollection<Document> settings = this.mongo.getCollection(SettingsStore.COLLECTION);
		MOVED.forEach((old, renamed) -> {
			Document found = settings.find(Filters.eq("_id", old)).first();
			if (Objects.nonNull(found)) {
				Document kept = new Document(found);
				kept.put("_id", renamed);
				settings.replaceOne(Filters.eq("_id", renamed), kept, new ReplaceOptions().upsert(true));
				settings.deleteOne(Filters.eq("_id", old));
			}
		});
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar seeds its own names back.
	}
}
