package capital.scalable.agent.migration;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.config.SettingsStore;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("M039 removes the reports' provider and effort under their old names only")
class M039RetireUngroupedReportModelSettingsTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("the old names go; the grouped names and the yaml-shaped providers stay")
	void removesOnlyTheOldNames() {
		var settings = this.mongo.getCollection(SettingsStore.COLLECTION);
		settings.insertOne(new Document("_id", "agent.scheduled-reports.provider").append("value", "antigravity"));
		settings.insertOne(new Document("_id", "agent.scheduled-reports.effort").append("value", "DEFAULT"));
		settings.insertOne(new Document("_id", "agent.scheduled-reports.model-provider").append("value", "antigravity"));
		settings.insertOne(new Document("_id", "agent.scheduled-reports.model-effort").append("value", "LOW"));

		new M039RetireUngroupedReportModelSettings(this.mongo).apply();

		assertThat(settings.find().map(document -> document.getString("_id")))
				.containsExactlyInAnyOrder("agent.scheduled-reports.model-provider",
						"agent.scheduled-reports.model-effort");
	}
}
