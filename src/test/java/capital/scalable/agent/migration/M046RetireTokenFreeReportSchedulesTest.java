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

@DisplayName("M046 removes the schedules of the reports that became pages, and keeps the two briefs'")
class M046RetireTokenFreeReportSchedulesTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("every retired kind's switch and times go; the market and portfolio settings stay")
	void removesOnlyThePageKinds() {
		var settings = this.mongo.getCollection(SettingsStore.COLLECTION);
		for (String kind : new String[] { "pnl", "volume", "projection", "cash-flow", "alerts",
				"earnings-reaction" }) {
			settings.insertOne(new Document("_id", "agent.scheduled-reports." + kind + ".enabled").append("value", true));
			settings.insertOne(new Document("_id", "agent.scheduled-reports." + kind + ".cron").append("value", "x"));
		}
		settings.insertOne(new Document("_id", "agent.scheduled-reports.market.cron").append("value", "x"));
		settings.insertOne(new Document("_id", "agent.scheduled-reports.portfolio.research").append("value", true));
		settings.insertOne(new Document("_id", "agent.scheduled-reports.tick").append("value", "x"));

		new M046RetireTokenFreeReportSchedules(this.mongo).apply();

		assertThat(settings.find().map(document -> document.getString("_id")))
				.containsExactlyInAnyOrder("agent.scheduled-reports.market.cron",
						"agent.scheduled-reports.portfolio.research", "agent.scheduled-reports.tick");
	}
}
