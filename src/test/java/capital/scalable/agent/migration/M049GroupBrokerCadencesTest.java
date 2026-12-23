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

@DisplayName("M049 moves the snapshot and transactions cadences under agent.ingest, keeping a person's values")
class M049GroupBrokerCadencesTest extends MongoBackedIT {

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void wipe() {
		this.mongo.getDb().drop();
	}

	@Test
	@DisplayName("a stored cadence replaces the seeded default under its new name, and the old keys go")
	void moves() {
		var settings = this.mongo.getCollection(SettingsStore.COLLECTION);
		settings.insertOne(new Document("_id", "agent.ingest.snapshot.cron").append("value", "0 * * * * *"));
		settings.insertOne(new Document("_id", "agent.monitor.cron").append("value", "0 */2 * * * *"));
		settings.insertOne(new Document("_id", "agent.broker.history-sync-cron").append("value", "0 */7 * * * *"));
		settings.insertOne(new Document("_id", "agent.ingest.session.cron").append("value", "0 */15 * * * *"));

		new M049GroupBrokerCadences(this.mongo).apply();

		assertThat(settings.find().map(document -> document.getString("_id")))
				.containsExactlyInAnyOrder("agent.ingest.snapshot.cron", "agent.ingest.transactions.cron",
						"agent.ingest.session.cron");
		assertThat(settings.find(new Document("_id", "agent.ingest.snapshot.cron")).first().getString("value"))
				.isEqualTo("0 */2 * * * *");
		assertThat(settings.find(new Document("_id", "agent.ingest.transactions.cron")).first().getString("value"))
				.isEqualTo("0 */7 * * * *");
	}
}
