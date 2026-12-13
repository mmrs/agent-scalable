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

@DisplayName("M043 removes the price bar's switch from the settings collection, and nothing else")
class M043RetirePriceCaptureSwitchTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("the switch goes; a neighbouring setting stays")
	void removesOnlyTheSwitch() {
		var settings = this.mongo.getCollection(SettingsStore.COLLECTION);
		settings.insertOne(new Document("_id", "agent.prices.enabled").append("value", true));
		settings.insertOne(new Document("_id", "agent.prices.default-columns").append("value", 2));

		new M043RetirePriceCaptureSwitch(this.mongo).apply();

		assertThat(settings.find().map(document -> document.getString("_id")))
				.containsExactly("agent.prices.default-columns");
	}
}
