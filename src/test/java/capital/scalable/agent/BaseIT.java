package capital.scalable.agent;

import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The base every test that needs a Spring context extends.
 *
 * <p>Twenty-two tests were each declaring the same four properties by hand, and the duplication was
 * not merely untidy — it is how the dangerous setting spread. Four of them carry
 * {@code agent.monitor.enabled=true}, three only because they want the schedule *bean* to exist,
 * and each inherited a live one-minute timer over fixture holdings as a side effect nobody chose.
 * On 2026-08-09 those timers delivered seven real Telegram alerts to a real phone.
 *
 * <p>What this class fixes is the default. A new context test now starts safe without its author
 * knowing why any of it matters, and a test that genuinely needs a running monitor has to say so
 * explicitly, which makes it visible in review.
 *
 * <p><b>Deliberately not here:</b> the credentials. Those are neutralised in
 * {@code src/test/resources/application-test.yaml}, which is the default profile for anything on
 * the test classpath because {@code application.properties} there overrides
 * {@code spring.profiles.default}. That covers an IDE run as well, which a base class cannot —
 * a test that forgets to extend this one is still unable to reach a real account.
 *
 * <p>Context caching keys on the merged configuration, so every subclass that adds nothing shares
 * one context. A subclass that overrides a property gets its own, which is the cost of needing
 * something different and is worth paying knowingly.
 */
@SpringBootTest(
		classes = AgentServerApplication.class,
		webEnvironment = SpringBootTest.WebEnvironment.MOCK,
		properties = {
				"agent.security.token=test-token-that-is-long-enough-32ch",

				// Off unless a test asks for it. This is the line that would have prevented the
				// incident: three of the four contexts that had it on did not want a timer.
				"agent.monitor.enabled=false",

				// No `sc` process is ever created with this set, so no test can reach the broker
				// even if it reaches for it.
				"agent.broker.fixtures=tests/fixtures",

				// The database is excluded rather than pointed somewhere harmless: a test that
				// needs persistence should say so and get its own context.
				"spring.autoconfigure.exclude="
						+ "org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration,"
						+ "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration",
		})
public abstract class BaseIT {

	/**
	 * The database the suite runs against, started once and reaped when the JVM exits.
	 *
	 * <p>Here rather than in each test because the lifecycle is the thing worth owning in one
	 * place: a container per class costs more than the tests do, and six copies of "start it, and
	 * remember to stop it" is five chances to forget. Testcontainers' own reaper stops it, so
	 * nothing has to.
	 *
	 * <p>It replaces a hard-coded {@code 127.0.0.1:27017} and a probe in front of every database
	 * test. Two things were wrong with that. The guarantees most worth having — that alert state
	 * survives a restart, that the migration changelog applies, that a TTL is never put on durable
	 * state — ran only where a database happened to be up, and reported success everywhere else
	 * without testing anything. And the probe was not uniform: a test that merely booted the
	 * context handed the driver an unreachable address instead, and the driver retries every
	 * thirty seconds rather than failing, so the suite hung with no indication of why.
	 *
	 * <p>Null when Docker is absent. Kept skippable deliberately: the engine and safety suites
	 * must stay runnable on a machine with nothing installed, and a build that goes red for a
	 * missing service teaches people to ignore red builds. What is gone is the silent hang —
	 * {@link #mongoAvailable()} answers in seconds.
	 */
	private static final MongoDBContainer MONGO = startMongo();

	private static MongoDBContainer startMongo() {
		try {
			// Pinned. A suite whose database version can change underneath it starts failing on a
			// day nothing in this repository changed.
			MongoDBContainer container =
					new MongoDBContainer(DockerImageName.parse("mongo:7.0.28"));
			container.start();
			return container;
		}
		catch (RuntimeException | LinkageError ex) {
			// Said out loud, not swallowed. A silent fallback here is indistinguishable from
			// having no Docker at all, and the difference matters: one is a machine without the
			// tool, the other is a misconfigured daemon that a line of output would identify.
			System.err.println("[BaseIT] no test database: " + ex);
			return null;
		}
	}

	/** False when Docker is not available; the database-backed tests skip rather than hang. */
	public static boolean mongoAvailable() {
		return MONGO != null && MONGO.isRunning();
	}

	/** The container's own address — no test names a host or a port. */
	public static String mongoConnectionString() {
		return mongoAvailable() ? MONGO.getConnectionString() : "mongodb://127.0.0.1:27017";
	}

	/**
	 * Point every context at the container, and never let one wait on a database that is not there.
	 *
	 * <p>The exclusion above keeps most contexts away from the database entirely, but not all of
	 * them: something in the application opens a client and writes regardless, and the profile's
	 * URI sent it to {@code localhost:27017}. When nothing answered there the driver did not fail —
	 * its default is to keep selecting a server for thirty seconds and then try again — so a suite
	 * missing a database hung instead of reporting anything, for as long as anyone let it.
	 *
	 * <p>Hence both halves: the address of a database that exists, and a selection timeout short
	 * enough that being wrong about that is a failure rather than a wait.
	 */
	@DynamicPropertySource
	static void mongoProperties(DynamicPropertyRegistry registry) {
		registry.add("MONGO_URI", () -> mongoConnectionString() + "/?serverSelectionTimeoutMS=3000");
		registry.add("spring.mongodb.uri",
				() -> mongoConnectionString() + "/?serverSelectionTimeoutMS=3000");
	}
}
