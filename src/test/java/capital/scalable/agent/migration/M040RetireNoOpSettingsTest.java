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

@DisplayName("M040 removes the settings nothing read from the collection, and nothing else")
class M040RetireNoOpSettingsTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("the windows and the macOS banner options go; their neighbours stay")
	void removesOnlyTheWindows() {
		var settings = this.mongo.getCollection(SettingsStore.COLLECTION);
		settings.insertOne(new Document("_id", "agent.usage.retention").append("value", "90d"));
		settings.insertOne(new Document("_id", "agent.reports.journal-retention").append("value", "365d"));
		settings.insertOne(new Document("_id", "agent.earnings.calendar.retention").append("value", "1825d"));
		settings.insertOne(new Document("_id", "agent.notifications.sender").append("value", "com.apple.Terminal"));
		settings.insertOne(new Document("_id", "agent.notifications.timeout").append("value", "5s"));
		settings.insertOne(new Document("_id", "agent.earnings.calendar.horizon").append("value", "300d"));

		new M040RetireNoOpSettings(this.mongo).apply();

		assertThat(settings.find().map(document -> document.getString("_id")))
				.containsExactlyInAnyOrder("agent.notifications.timeout", "agent.earnings.calendar.horizon");
	}
}
