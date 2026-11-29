package capital.scalable.agent.console;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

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
		String page = get(CONSOLE_PORT, "/console/jobs", false).body();

		assertThat(page).contains("scheduled jobs", "Next run", "⚙️ Settings sync", "id=\"live\"",
				"data-seconds=\"1\"", "data-key=\"⚙️ Settings sync\"");
	}

	@Test
	@DisplayName("Health shows the database answering, memory, the settings sync and the jobs")
	void health() throws Exception {
		String page = get(CONSOLE_PORT, "/console/health", false).body();

		assertThat(page).contains("System health", "answering", "Heap", "Last sync", "Last run failed", "CPU, whole machine",
				"id=\"live\"", "data-seconds=\"1\"").as("the start's own read is a sync").doesNotContain("not yet");
	}

	@Test
	@DisplayName("Health's Setup names each optional part and the secret that turns it on, never a value")
	void setupNamesWhatIsOff() throws Exception {
		String page = get(CONSOLE_PORT, "/console/health", false).body();

		assertThat(page).contains("Setup", "Telegram alerts and chat", "off · set FINNHUB_API_KEY",
				"Browser notifications", "Broker CLI (sc)");
	}

	@Test
	@DisplayName("Session renders with no sign-in recorded, offering none where the sign-in is not wired")
	void sessionWithNoneRecorded() throws Exception {
		this.mongo.dropCollection(SessionSightingEntity.COLLECTION);

		var page = get(CONSOLE_PORT, "/console/session", false);

		assertThat(page.statusCode()).isEqualTo(200);
		assertThat(page.body()).contains("Broker session", "No sign-in recorded yet.");
	}

	@Test
	@DisplayName("Session shows the newest sign-in with its estimated end and reminder")
	void sessionShowsTheNewest() throws Exception {
		this.mongo.dropCollection(SessionSightingEntity.COLLECTION);
		this.mongo.insert(new Document("_id", "old").append("firstSeenAt", Date.from(Instant.parse("2026-01-01T08:00:00Z"))),
				SessionSightingEntity.COLLECTION);
		this.mongo.insert(new Document("_id", "new").append("firstSeenAt", Date.from(Instant.parse("2026-11-20T08:12:00Z"))),
				SessionSightingEntity.COLLECTION);

		String page = get(CONSOLE_PORT, "/console/session", false).body();

		assertThat(page).contains("20.11.2026 09:12", "Ends (estimated)", "due ").doesNotContain("01.01.2026");
	}

	@Test
	@DisplayName("Session says a sign-in is read-only only when it declared so, and warns when it did not")
	void sessionShowsTheAccess() throws Exception {
		this.mongo.dropCollection(SessionSightingEntity.COLLECTION);
		// Inside the session's lifetime, counted from now: a fixed date ages out and hides the warning.
		Instant now = this.clock.instant();
		this.mongo.insert(new Document("_id", "ro").append("firstSeenAt", Date.from(now.minus(Duration.ofDays(1))))
				.append("mode", "local_read_only").append("readOnly", true), SessionSightingEntity.COLLECTION);

		assertThat(get(CONSOLE_PORT, "/console/session", false).body()).contains("🔐 Read-only")
				.doesNotContain("This sign-in is not read-only");

		this.mongo.insert(new Document("_id", "full").append("firstSeenAt", Date.from(now.minus(Duration.ofHours(1))))
				.append("mode", "").append("readOnly", false), SessionSightingEntity.COLLECTION);

		assertThat(get(CONSOLE_PORT, "/console/session", false).body())
				.contains("⚠️ Not read-only · no mode declared", "This sign-in is not read-only");
	}

	@Test
	@DisplayName("Session shows a sign-in the session file no longer holds as signed out")
	void sessionShowsTheSignOut() throws Exception {
		this.mongo.dropCollection(SessionSightingEntity.COLLECTION);
		this.mongo.insert(new Document("_id", "gone").append("firstSeenAt", Date.from(Instant.parse("2026-11-20T08:12:00Z")))
				.append("mode", "").append("readOnly", false)
				.append("endedAt", Date.from(Instant.parse("2026-11-21T07:00:00Z"))), SessionSightingEntity.COLLECTION);

		assertThat(get(CONSOLE_PORT, "/console/session", false).body())
				.contains("Signed out", "noticed 21.11.2026 08:00").doesNotContain("This sign-in is not read-only");
	}

	@Test
	@DisplayName("Session shows how the last sign-in ended, a failure included")
	void sessionShowsTheLastAttempt() throws Exception {
		this.activity.record(Kind.BROKER_SIGN_IN, "Started a read-only broker sign-in from the console", "you");
		this.activity.record(Kind.BROKER_SIGN_IN_ENDED,
				"❌ Sign-in ended with exit code 1; nothing changed. Reply /login to try again.", "agent");

		String page = get(CONSOLE_PORT, "/console/session", false).body();

		assertThat(page).contains("Last attempt", "exit code 1", "data-attempt=");
	}

	@Test
	@DisplayName("all three are behind the sign-in")
	void needSignIn() throws Exception {
		this.browser = Browser.fresh();
		assertThat(get(CONSOLE_PORT, "/console/jobs", false).statusCode()).isEqualTo(302);
		assertThat(get(CONSOLE_PORT, "/console/health", false).statusCode()).isEqualTo(302);
		assertThat(get(CONSOLE_PORT, "/console/session", false).statusCode()).isEqualTo(302);
	}
}
