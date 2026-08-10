package capital.scalable.agent.store;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;

import org.springframework.data.mongodb.core.MongoTemplate;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The MongoDB implementations, held to the same contract as the in-memory ones.
 *
 * <p>Runs against a local instance and is <em>skipped</em>, not failed, when none is reachable:
 * the engine and safety suites must stay runnable on a machine with no database, and a build that
 * goes red for a missing service teaches people to ignore red builds.
 *
 * <p>Uses a throwaway database dropped afterwards, so it can never touch real agent state.
 */
@DisplayName("MongoDB repositories")
class MongoRepositoriesTest extends RepositoryContract {

	private static final String URI = "mongodb://127.0.0.1:27017";

	private static final String DATABASE = "agent_repository_contract_test";

	private static MongoClient client;

	private static MongoTemplate template;

	private static boolean reachable;

	@BeforeAll
	static void connect() {
		try {
			client = MongoClients.create(URI + "/?serverSelectionTimeoutMS=1500");
			template = new MongoTemplate(client, DATABASE);
			template.getCollectionNames();
			reachable = true;
		}
		catch (RuntimeException ex) {
			reachable = false;
		}
	}

	@AfterAll
	static void cleanUp() {
		if (client != null) {
			if (reachable) {
				client.getDatabase(DATABASE).drop();
			}
			client.close();
		}
	}

	@BeforeEach
	void requireMongoAndStartClean() {
		assumeTrue(reachable, "no MongoDB on " + URI + " — skipping the persistent contract");
		template.getDb().drop();
	}

	@Override
	protected AlertStateRepository alertState() {
		return new MongoAlertStateRepository(template);
	}

	@Override
	protected CycleStateRepository cycleState() {
		return new MongoCycleStateRepository(template);
	}

	@Override
	protected ExtremeStateRepository extremeState() {
		return new MongoExtremeStateRepository(template);
	}
}
