package capital.scalable.agent;

import java.util.Set;

import capital.scalable.agent.ingest.service.SnapshotIngestService;
import org.junit.jupiter.api.BeforeEach;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.github.dockerjava.api.model.Ulimit;

import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The base every test that needs a Spring context extends.
 *
 * <p>Twenty-two tests each declared the same four properties by hand, which is how the dangerous
 * setting spread: four carry {@code agent.monitor.enabled=true}, three only because they want the
 * schedule *bean*, and each inherited a live one-minute timer over fixture holdings.
 *
 * <p>On 2026-08-09 those timers delivered seven real Telegram alerts to a real phone.
 *
 * <p>What this class fixes is the default. A new context test now starts safe without its author
 * knowing why any of it matters, and a test that genuinely needs a running monitor has to say so
 * explicitly, which makes it visible in review.
 *
 * <p><b>Deliberately not here:</b> the credentials. They are neutralised in
 * {@code src/test/resources/application-test.yaml}, the test classpath's default profile because
 * {@code application.properties} there overrides {@code spring.profiles.default}.
 *
 * <p>That covers an IDE run too, which a base class cannot: forgetting to extend this one still
 * reaches no account.
 *
 * <p>Context caching keys on the merged configuration, so every subclass that adds nothing shares
 * one context. A subclass that overrides a property gets its own, which is the cost of needing
 * something different and is worth paying knowingly.
 */
@Testcontainers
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
	 * The suite's one database, with a file-descriptor limit mongod can actually work under.
	 *
	 * <p>Docker's default soft {@code nofile} is 1024; mongod asks for 64000. Every WiredTiger
	 * collection is a file, and the suite's databases together crossed it.
	 *
	 * <p>{@code __wt_open} then failed inside collection creation, WiredTiger panicked, and mongod
	 * aborted with exit 14 mid-suite.
	 *
	 * <p>It presents as unrelated tests timing out on connection, which is why it is named here.
	 */
	private static final MongoDBContainer MONGO =
			new MongoDBContainer(DockerImageName.parse("mongo:7.0.28"))
					.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
							// Loopback only: it has no password, and Docker's ports pass a host firewall.
							.withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), new ExposedPort(27017)))
							.withUlimits(new Ulimit[] {new Ulimit("nofile", 64000L, 64000L)}));

	private static RuntimeException failure;

	// Stored rather than rethrown. An exception escaping a static initializer marks the class
	// erroneous, so only the first test to arrive would carry the cause and every later one would
	// get a bare NoClassDefFoundError naming its own subclass.
	static {
		try {
			MONGO.start();
		}
		catch (RuntimeException | LinkageError ex) {
			failure = new IllegalStateException(
					"no test database: Docker has to be running for the database-backed tests, "
							+ "which do not skip and have no localhost fallback", ex);
		}
	}

	private static MongoDBContainer mongo() {
		if (failure != null) {
			throw failure;
		}
		return MONGO;
	}

	@DynamicPropertySource
	static void mongo(DynamicPropertyRegistry registry) {
		registry.add("spring.mongodb.uri", BaseIT::mongoConnectionString);
	}

	@Autowired
	private MongoTemplate database;

	// `instruments` and the mongock collections hold state resolved at startup,
	// and `settings` is what the context was bound from: emptied, the next sync would be refused.
	//
	// `usage_events` is subtler: UsageRecorderService keeps an in-process counter beside the
	// durable tally and prefers the durable one whenever it is non-empty, so emptying it makes
	// the count fall mid-test.
	private static final Set<String> KEPT_BETWEEN_TESTS = Set.of("instruments", "usage_events",
			"settings");

	@BeforeEach
	void startFromCleanState() {
		for (String collection : this.database.getCollectionNames()) {
			if (!KEPT_BETWEEN_TESTS.contains(collection) && !collection.startsWith("mongock")) {
				this.database.remove(new Query(), collection);
			}
		}
	}

	@Autowired
	private SnapshotIngestService snapshotIngest;

	/**
	 * Reads the fixtures into the stored snapshot, as the ingest does in production. The readers
	 * under test take what is stored, so a test that needs a portfolio calls this first; one that
	 * asserts on an empty store does not.
	 */
	protected void ingestFixtures() {
		this.snapshotIngest.ingest();
	}

	/** The container's own address — no test names a host or a port, and there is no fallback. */
	public static String mongoConnectionString() {
		String uri = mongo().getConnectionString();
		// Not waiting for the disk on every write: a throwaway database has nothing to survive.
		return uri + (uri.contains("?") ? "&" : "?") + "w=1&journal=false";
	}
}
