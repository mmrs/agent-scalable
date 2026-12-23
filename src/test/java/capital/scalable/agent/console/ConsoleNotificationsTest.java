package capital.scalable.agent.console;

import java.util.Map;

import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("a browser's notifications are paused, narrowed and removed from the console")
class ConsoleNotificationsTest extends ConsoleIT {

	private static final String ID = "test-browser";

	@Autowired
	private MongoTemplate mongo;

	@BeforeEach
	void seedAndSignIn() throws Exception {
		clear();
		this.mongo.getCollection("push_subscriptions").insertOne(new Document("_id", ID)
				.append("endpoint", "https://fcm.googleapis.com/test").append("device", "Mac · Chrome"));
		signIn();
	}

	@AfterEach
	void clear() {
		this.mongo.getCollection("push_subscriptions").deleteMany(new Document());
	}

	private Document stored() {
		return this.mongo.getCollection("push_subscriptions").find(new Document("_id", ID)).first();
	}

	private String press(String action, String field, String value, String id) throws Exception {
		return form(CONSOLE_PORT, "/console/push/" + action,
				Map.of("id", id, field, value, "_csrf", csrf("/console/api/me"))).body();
	}

	@Test
	@DisplayName("a pause is stored and lifted again")
	void pausesAndResumes() throws Exception {
		assertThat(press("pause", "hours", "8", ID)).contains("Paused.");
		assertThat(stored().get("pausedUntil")).isNotNull();

		assertThat(press("pause", "hours", "0", ID)).contains("Resumed.");
		assertThat(stored().get("pausedUntil")).isNull();
	}

	@Test
	@DisplayName("one browser is narrowed to the kinds ticked, and removed")
	void narrowsAndRemoves() throws Exception {
		assertThat(press("kinds", "kind", "SELL", ID)).contains("Saved.");
		assertThat(stored().getList("kinds", String.class)).containsExactly("SELL");

		assertThat(press("remove", "x", "", ID)).contains("Removed");
		assertThat(stored()).isNull();
	}

	@Test
	@DisplayName("a browser no longer stored is never called paused or saved")
	void aMissingBrowserIsRefused() throws Exception {
		assertThat(press("pause", "hours", "8", "gone")).contains("no longer gets notifications")
				.doesNotContain("Paused.");
		assertThat(press("kinds", "kind", "SELL", "gone")).doesNotContain("Saved.");
	}

	@Test
	@DisplayName("an address that is no push service is not subscribed")
	void refusesAForeignAddress() throws Exception {
		assertThat(form(CONSOLE_PORT, "/console/push/subscribe", Map.of("endpoint", "https://example.com/x",
				"p256dh", "k", "auth", "a", "_csrf", csrf("/console/api/me"))).statusCode()).isIn(400, 409);
		assertThat(this.mongo.getCollection("push_subscriptions").countDocuments()).isEqualTo(1);
	}
}
