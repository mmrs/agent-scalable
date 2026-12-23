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

@DisplayName("M050 removes the stored file-name patterns and leaves every other setting")
class M050RetireReportFilenameSettingsTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("the eight patterns go, a neighbouring report setting stays")
	void removesOnlyThePatterns() {
		var settings = this.mongo.getCollection(SettingsStore.COLLECTION);
		M050RetireReportFilenameSettings.RETIRED.forEach(key ->
				settings.insertOne(new Document("_id", key).append("value", "x")));
		settings.insertOne(new Document("_id", "agent.reports.max-news-per-instrument").append("value", 2));

		new M050RetireReportFilenameSettings(this.mongo).apply();

		assertThat(settings.find().map(document -> document.getString("_id")))
				.containsExactly("agent.reports.max-news-per-instrument");
	}
}
