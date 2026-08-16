package capital.scalable.agent;

import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.Set;

import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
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

				// The container, not an exclusion. There are no in-memory repositories to fall
				// back to any more, so a context without a database has nothing to run on — and
				// the fixture-run suffix keeps these writes out of any live database anyway.
				"spring.mongodb.database=agent_base_it",
		})
public abstract class BaseIT {

	/**
	 * The container's address, for every context in this family.
	 *
	 * <p>Registered here rather than as a static property because the port is only known once the
	 * container is up, and it starts on first request.
	 */
	@DynamicPropertySource
	static void mongo(DynamicPropertyRegistry registry) {
		registry.add("spring.mongodb.uri", BaseIT::mongoConnectionString);
	}

	private static final Set<String> KEPT_BETWEEN_TESTS = Set.of("instruments", "usage_events");

	@Autowired
	private MongoTemplate database;

	/**
	 * Every test starts on an empty database.
	 *
	 * <p>These contexts used to hold their state in memory, so each got a fresh one for free. They
	 * share a real database now, and without this a test reads what an earlier one left — which is
	 * how {@code neverRanIsNotCurrent} began failing on a cycle another test had stamped.
	 *
	 * <p>Three are left alone, and neither exclusion is free. {@code instruments} and the mongock
	 * collections carry migration state the context resolved at startup — but discovery writes
	 * there too ({@code PortfolioService} records every ISIN it sees), so those rows accumulate
	 * across the run. That is tolerable only because the fixtures are fixed: the same reads
	 * discover the same instruments in any order. A test asserting a count would not be safe.
	 *
	 * <p>{@code usage_events} is subtler: {@code UsageRecorder} keeps an in-process counter beside
	 * the durable tally and prefers the durable one whenever it is non-empty, so emptying only the
	 * durable half makes the count fall mid-test — which is how {@code UsageIsRecordedTest} started
	 * failing.
	 */
	@BeforeEach
	void startFromCleanState() {
		for (String collection : this.database.getCollectionNames()) {
			if (!KEPT_BETWEEN_TESTS.contains(collection) && !collection.startsWith("mongock")) {
				this.database.remove(new Query(), collection);
			}
		}
	}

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
	 * <p>Required, not optional: a database-backed test that cannot reach a container fails. It
	 * used to skip and fall back to {@code 127.0.0.1:27017}, which meant the durability guarantees
	 * went unverified on any machine without Docker while the build stayed green — and, worse, that
	 * a developer's own local MongoDB could answer instead of the pinned container.
	 */
	private static MongoDBContainer mongo;

	private static RuntimeException failure;

	/**
	 * Started on first request rather than at class load, so a run of only the engine and safety
	 * suites — neither of which boots a context — pays nothing for Docker. Every context test now
	 * asks, through the property above, and for all of them a container that will not start is the
	 * test result rather than a skip.
	 */
	private static synchronized MongoDBContainer startMongo() {
		if (mongo != null) {
			return mongo;
		}
		// Remembered, so a Docker that is not there is waited for once rather than once per
		// database-backed class.
		if (failure != null) {
			throw failure;
		}
		try {
			// Pinned. A suite whose database version can change underneath it starts failing on a
			// day nothing in this repository changed.
			MongoDBContainer container =
					new MongoDBContainer(DockerImageName.parse("mongo:7.0.28"));
			container.start();
			mongo = container;
			return mongo;
		}
		catch (RuntimeException | LinkageError ex) {
			failure = new IllegalStateException(
					"no test database: Docker has to be running for the database-backed tests, "
							+ "which do not skip and have no localhost fallback", ex);
			throw failure;
		}
	}

	/** The container's own address — no test names a host or a port, and there is no fallback. */
	public static String mongoConnectionString() {
		return startMongo().getConnectionString();
	}
}
