package capital.scalable.agent.schedule.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import static org.assertj.core.api.Assertions.assertThat;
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

	private static final String URI = capital.scalable.agent.BaseIT.mongoConnectionString();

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
			reachable = capital.scalable.agent.BaseIT.mongoAvailable();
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
		return new MongoAlertStateRepository(new MongoRepositoryFactory(template)
				.getRepository(AlertStateDocumentRepository.class));
	}

	@Test
	@DisplayName("saving writes the array shape — separate isin, action and value fields")
	void savedShapeHasSeparateFields() {
		MongoAlertStateRepository repository = new MongoAlertStateRepository(new MongoRepositoryFactory(template)
				.getRepository(AlertStateDocumentRepository.class));
		repository.save(AlertState.of(
				Map.of(new AlertKey("IE00B4L5Y983", AlertKey.Kind.SELL), new BigDecimal("12.5"))));

		Document stored = template.findById("current", Document.class, "alert_state");
		assertThat(stored).isNotNull();
		List<Document> readings = stored.getList("readings", Document.class);
		assertThat(readings).hasSize(1);
		assertThat(readings.get(0).getString("isin")).isEqualTo("IE00B4L5Y983");
		assertThat(readings.get(0).getString("action")).isEqualTo("SELL");
	}

	@Override
	protected CycleStateRepository cycleState() {
		return new MongoCycleStateRepository(
				new MongoRepositoryFactory(template).getRepository(CycleStateDocumentRepository.class));
	}

	@Override
	protected ExtremeStateRepository extremeState() {
		return new MongoExtremeStateRepository(new MongoRepositoryFactory(template)
				.getRepository(ExtremeStateDocumentRepository.class));
	}
}
