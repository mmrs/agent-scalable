package capital.scalable.agent.migration;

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
 * Moves the briefs' settings from {@code agent.scheduled-reports.*} to {@code agent.research.*},
 * keeping every value a person set.
 *
 * <p>The seed has already inserted the new keys with defaults, so each stored value replaces its
 * default and the old documents are removed.
 *
 * <p>The portfolio research switch is dropped: research is what the portfolio brief is.
 */
@ChangeUnit(id = "renameScheduledReportsToResearch-048", order = "048", author = "system")
public class M048RenameScheduledReportsToResearch {

	static final String OLD = "agent.scheduled-reports.";

	static final String NEW = "agent.research.";

	static final String DROPPED = OLD + "portfolio.research";

	private final MongoTemplate mongo;

	public M048RenameScheduledReportsToResearch(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		MongoCollection<Document> settings = this.mongo.getCollection(SettingsStore.COLLECTION);
		for (Document old : settings.find(Filters.regex("_id", "^" + java.util.regex.Pattern.quote(OLD))).into(
				new java.util.ArrayList<>())) {
			String key = old.getString("_id");
			if (!key.equals(DROPPED)) {
				String renamed = NEW + key.substring(OLD.length());
				Document kept = new Document(old);
				kept.put("_id", renamed);
				settings.replaceOne(Filters.eq("_id", renamed), kept, new ReplaceOptions().upsert(true));
			}
			settings.deleteOne(Filters.eq("_id", key));
		}
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar seeds its own names back.
	}
}
