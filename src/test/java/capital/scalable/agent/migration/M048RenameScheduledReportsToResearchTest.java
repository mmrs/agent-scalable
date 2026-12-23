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

@DisplayName("M048 moves the briefs' settings to agent.research, keeping a person's values over seeded defaults")
class M048RenameScheduledReportsToResearchTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("a stored value replaces the default the seed inserted, old keys go, the research switch is dropped")
	void renames() {
		var settings = this.mongo.getCollection(SettingsStore.COLLECTION);
		settings.insertOne(new Document("_id", "agent.research.model-effort").append("value", "LOW"));
		settings.insertOne(new Document("_id", "agent.scheduled-reports.model-effort").append("value", "HIGH"));
		settings.insertOne(new Document("_id", "agent.scheduled-reports.market.enabled").append("value", false));
		settings.insertOne(new Document("_id", "agent.scheduled-reports.portfolio.research").append("value", true));
		settings.insertOne(new Document("_id", "agent.watch.enabled").append("value", true));

		new M048RenameScheduledReportsToResearch(this.mongo).apply();

		assertThat(settings.find().map(document -> document.getString("_id")))
				.containsExactlyInAnyOrder("agent.research.model-effort", "agent.research.market.enabled",
						"agent.watch.enabled");
		assertThat(settings.find(new Document("_id", "agent.research.model-effort")).first().getString("value"))
				.isEqualTo("HIGH");
		assertThat(settings.find(new Document("_id", "agent.research.market.enabled")).first().getBoolean("value"))
				.isFalse();
	}
}
