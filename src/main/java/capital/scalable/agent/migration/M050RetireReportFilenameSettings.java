package capital.scalable.agent.migration;

import java.util.List;

import org.bson.Document;

import capital.scalable.agent.config.SettingsStore;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;

/** Removes the stored file-name patterns of reports that are no longer written as files. */
@ChangeUnit(id = "retireReportFilenameSettings-050", order = "050", author = "system")
public class M050RetireReportFilenameSettings {

	static final List<String> RETIRED = List.of(
			"agent.reports.portfolio-filename", "agent.reports.pnl-filename",
			"agent.reports.volume-filename", "agent.reports.projection-filename",
			"agent.reports.cash-flow-filename", "agent.reports.market-filename",
			"agent.reports.alerts-filename", "agent.reports.earnings-reaction-filename");

	private final MongoTemplate mongo;

	public M050RetireReportFilenameSettings(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		this.mongo.getCollection(SettingsStore.COLLECTION)
				.deleteMany(new Document("_id", new Document("$in", RETIRED)));
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar seeds its own names back.
	}
}
