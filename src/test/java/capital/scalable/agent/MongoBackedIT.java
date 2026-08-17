package capital.scalable.agent;

import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The base for tests that need the database wired for real.
 *
 * <p>Deliberately not a {@link BaseIT}: that base excludes Mongo auto-configuration precisely so
 * most contexts never touch a database, and un-excluding it from a subclass would race two
 * property mechanisms against each other.
 *
 * <p>This is the opposite family — persistence on, broker off — and it shares {@code BaseIT}'s
 * container rather than its context.
 *
 * <p>Three classes each pointed the same container at a private throwaway database, and each
 * private name was a private property set, which is a full application boot per class.
 *
 * <p>One shared database plus a wipe before every test buys the same isolation for one boot: what
 * a test needs is a database with nothing of anyone else's in it, not a database nobody else has
 * ever named.
 *
 * <p>Failed, not skipped, when Docker is absent — same posture as {@code BaseIT}, same reason.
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
	void startClean() {
		this.mongo.getCollectionNames()
				.forEach(name -> this.mongo.remove(new Query(), name));
	}
}
