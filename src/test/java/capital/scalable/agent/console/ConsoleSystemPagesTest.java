package capital.scalable.agent.console;

import capital.scalable.agent.activity.entity.ActivityEventEntity;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.broker.entity.SessionSightingEntity;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the Jobs, Health and Session pages show the server's own state, behind the sign-in")
class ConsoleSystemPagesTest extends ConsoleIT {

	@Autowired
	private MongoTemplate mongo;

	@Autowired
	private ActivityService activity;

	@Autowired
	private Clock clock;

	@BeforeEach
	void signInFirst() throws Exception {
		signIn();
	}

	@Test
	@DisplayName("Jobs lists the scheduled jobs with their next run")
	void jobs() throws Exception {
		assertThat(get(CONSOLE_PORT, "/console/api/jobs", false).body()).contains("\"scheduled\":", "\"nextIn\":",
				"⚙️ Settings sync");
	}

	@Test
	@DisplayName("Health shows the database answering, memory, the settings sync and the jobs")
	void health() throws Exception {
		assertThat(get(CONSOLE_PORT, "/console/api/health", false).body())
				.contains("answering", "Heap", "Last sync", "Last run failed", "CPU, whole machine").as("the start's own read is a sync").doesNotContain("not yet");
	}

	@Test
	@DisplayName("Health's Setup names each optional part and the secret that turns it on, never a value")
	void setupNamesWhatIsOff() throws Exception {
		String page = get(CONSOLE_PORT, "/console/api/health", false).body();

		assertThat(page).contains("Setup", "Telegram alerts and chat", "off · set FINNHUB_API_KEY",
				"Browser notifications", "Broker CLI (sc)");
	}

	@Test
	@DisplayName("Session renders with no sign-in recorded, offering none where the sign-in is not wired")
	void sessionWithNoneRecorded() throws Exception {
		this.mongo.dropCollection(SessionSightingEntity.COLLECTION);

		var page = get(CONSOLE_PORT, "/console/api/session", false);

		assertThat(page.statusCode()).isEqualTo(200);
		assertThat(page.body()).contains("\"current\":null");
	}

	@Test
	@DisplayName("Session shows the newest sign-in with its estimated end and reminder")
	void sessionShowsTheNewest() throws Exception {
		this.mongo.dropCollection(SessionSightingEntity.COLLECTION);
		this.mongo.insert(new Document("_id", "old").append("firstSeenAt", Date.from(Instant.parse("2026-01-01T08:00:00Z"))),
				SessionSightingEntity.COLLECTION);
		this.mongo.insert(new Document("_id", "new").append("firstSeenAt", Date.from(Instant.parse("2026-11-20T08:12:00Z"))),
				SessionSightingEntity.COLLECTION);

		String page = get(CONSOLE_PORT, "/console/api/session", false).body();

		assertThat(page).contains("20.11.2026 09:12", "\"endsAt\":", "\"remindedAt\":null").doesNotContain("01.01.2026");
	}

	@Test
	@DisplayName("Session says a sign-in is read-only only when it declared so, and warns when it did not")
	void sessionShowsTheAccess() throws Exception {
		this.mongo.dropCollection(SessionSightingEntity.COLLECTION);
		// Inside the session's lifetime, counted from now: a fixed date ages out and hides the warning.
		Instant now = this.clock.instant();
		this.mongo.insert(new Document("_id", "ro").append("firstSeenAt", Date.from(now.minus(Duration.ofDays(1))))
				.append("mode", "local_read_only").append("readOnly", true), SessionSightingEntity.COLLECTION);

		assertThat(get(CONSOLE_PORT, "/console/api/session", false).body()).contains("\"readOnly\":true");

		this.mongo.insert(new Document("_id", "full").append("firstSeenAt", Date.from(now.minus(Duration.ofHours(1))))
				.append("mode", "").append("readOnly", false), SessionSightingEntity.COLLECTION);

		assertThat(get(CONSOLE_PORT, "/console/api/session", false).body())
				.contains("\"mode\":\"\"", "\"readOnly\":false", "\"ended\":false");
	}

	@Test
	@DisplayName("Session shows a sign-in the session file no longer holds as signed out")
	void sessionShowsTheSignOut() throws Exception {
		this.mongo.dropCollection(SessionSightingEntity.COLLECTION);
		this.mongo.insert(new Document("_id", "gone").append("firstSeenAt", Date.from(Instant.parse("2026-11-20T08:12:00Z")))
				.append("mode", "").append("readOnly", false)
				.append("endedAt", Date.from(Instant.parse("2026-11-21T07:00:00Z"))), SessionSightingEntity.COLLECTION);

		assertThat(get(CONSOLE_PORT, "/console/api/session", false).body())
				.contains("\"endedAt\":\"21.11.2026 08:00\"");
	}

	@Test
	@DisplayName("Session shows how the last sign-in ended, a failure included")
	void sessionShowsTheLastAttempt() throws Exception {
		this.activity.record(Kind.BROKER_SIGN_IN, "Started a read-only broker sign-in from the console", "you");
		this.activity.record(Kind.BROKER_SIGN_IN_ENDED,
				"❌ Sign-in ended with exit code 1; nothing changed. Reply /login to try again.", "agent");

		String page = get(CONSOLE_PORT, "/console/api/session", false).body();

		assertThat(page).contains("\"attempt\":{", "exit code 1", "\"waiting\":false");
	}

	@Test
	@DisplayName("a page's earlier address leads to the same page in the app, its filters kept")
	void earlierAddressesLead() throws Exception {
		for (String page : List.of("reports", "reports/pnl", "research/market", "research/market/2026-12-19",
				"holdings?isin=US0378331005", "transactions?kind=BUY&page=2", "activity?filter=settings", "jobs", "health",
				"calendar?month=2027-01&day=2027-01-14", "session", "profile", "settings")) {
			HttpResponse<String> moved = get(CONSOLE_PORT, "/console/" + page, false);
			assertThat(moved.statusCode()).as(page).isEqualTo(302);
			// Exactly: relative, and with nothing of the signed-in user added to it.
			assertThat(moved.headers().firstValue("Location")).as(page).hasValue("/console/app/" + page);
		}
	}

	@Test
	@DisplayName("all three are behind the sign-in")
	void needSignIn() throws Exception {
		this.browser = Browser.fresh();
		assertThat(get(CONSOLE_PORT, "/console/jobs", false).statusCode()).isEqualTo(302);
		assertThat(get(CONSOLE_PORT, "/console/health", false).statusCode()).isEqualTo(302);
		assertThat(get(CONSOLE_PORT, "/console/api/session", false).statusCode()).isEqualTo(302);
		for (String data : List.of("jobs", "health", "activity", "transactions", "research/market", "holdings", "reports", "me", "calendar", "session",
				"profile", "settings")) {
			assertThat(get(CONSOLE_PORT, "/console/api/" + data, false).statusCode()).as(data).isEqualTo(302);
		}
	}

	@Test
	@DisplayName("a sign-in a restart cut off stops being waited for once its time is up")
	void aLostSignInIsNotWaitedFor() throws Exception {
		this.activity.record(Kind.BROKER_SIGN_IN, "Started a read-only broker sign-in from the console", "you");
		assertThat(get(CONSOLE_PORT, "/console/api/session", false).body()).contains("\"waiting\":true");

		this.mongo.updateMulti(Query.query(Criteria.where("kind").is(Kind.BROKER_SIGN_IN)),
				Update.update("at", Instant.now().minus(Duration.ofHours(1))), ActivityEventEntity.class);

		assertThat(get(CONSOLE_PORT, "/console/api/session", false).body()).contains("\"waiting\":false");
	}
}
