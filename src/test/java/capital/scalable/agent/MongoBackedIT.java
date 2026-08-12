package capital.scalable.agent;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The base for tests that need the database wired for real.
 *
 * <p>Deliberately not a {@link BaseIT}: that base excludes Mongo auto-configuration precisely so
 * most contexts never touch a database, and un-excluding it from a subclass would race two
 * property mechanisms against each other. This is the opposite family — persistence on, broker
 * off — and it shares {@code BaseIT}'s container rather than its context.
 *
 * <p>Three classes each pointed the same container at a private throwaway database, and each
 * private name was a private property set, which is a full application boot per class. One shared
 * database plus a wipe before every test buys the same isolation for one boot: what a test needs
 * is a database with nothing of anyone else's in it, not a database nobody else has ever named.
 *
 * <p>Skipped, not failed, when Docker is absent — same posture as {@code BaseIT}, same reason.
 */
@SpringBootTest(
		classes = AgentServerApplication.class,
		webEnvironment = SpringBootTest.WebEnvironment.MOCK,
		properties = {
				"agent.security.token=test-token-that-is-long-enough-32ch",
				// NOT a fixture run: a fixture run correctly refuses to persist, and persistence
				// is the thing this family exists to test. The broker is never called — the
				// monitor is off.
				"agent.broker.fixtures=",
				"agent.monitor.enabled=false",
		})
public abstract class MongoBackedIT {

	private static boolean reachable;

	@BeforeAll
	static void probe() {
		try (MongoClient client = MongoClients.create(
				BaseIT.mongoConnectionString() + "/?serverSelectionTimeoutMS=1500")) {
			client.getDatabase("admin").listCollectionNames().first();
			reachable = BaseIT.mongoAvailable();
		}
		catch (RuntimeException ex) {
			reachable = false;
		}
	}

	@DynamicPropertySource
	static void mongo(DynamicPropertyRegistry registry) {
		// The short timeout keeps the Docker-less path failing in seconds instead of the
		// driver's default thirty per operation.
		registry.add("spring.mongodb.uri",
				() -> BaseIT.mongoConnectionString() + "/agent_it?serverSelectionTimeoutMS=3000");
		registry.add("spring.mongodb.database", () -> "agent_it");
	}

	@Autowired
	protected MongoTemplate mongo;

	@BeforeEach
	void requireDatabaseAndStartClean() {
		assumeTrue(reachable, "no MongoDB — skipping the database-backed tests");
		this.mongo.getCollectionNames()
				.forEach(name -> this.mongo.remove(new Query(), name));
	}
}
