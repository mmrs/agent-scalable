package capital.scalable.agent.migration;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;
import capital.scalable.agent.config.SettingsCatalogue;
import capital.scalable.agent.config.SettingsStore;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("M042 removes the plumbing keys from the settings collection, and nothing else")
class M042RetirePlumbingSettingsTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("plumbing goes; a setting the console still offers stays")
	void removesOnlyThePlumbing() {
		var settings = this.mongo.getCollection(SettingsStore.COLLECTION);
		M042RetirePlumbingSettings.RETIRED
				.forEach(key -> settings.insertOne(new Document("_id", key).append("value", 1)));
		settings.insertOne(new Document("_id", "agent.broker.history-sync-cron").append("value", "x"));

		new M042RetirePlumbingSettings(this.mongo).apply();

		assertThat(settings.find().map(document -> document.getString("_id")))
				.containsExactly("agent.broker.history-sync-cron");
	}

	@Test
	@DisplayName("every key it removes is protected, so none can be seeded or saved again")
	void retiredKeysAreProtected() {
		assertThat(M042RetirePlumbingSettings.RETIRED).allMatch(SettingsCatalogue::isProtected);
	}
}
