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
 * <p>Runs against {@code BaseIT}'s container and <em>fails</em> when there is none: an unverified
 * persistence contract must not read as a passing one.
 *
 * <p>Uses a throwaway database dropped afterwards, so it can never touch real agent state.
 */
@DisplayName("MongoDB repositories")
class MongoRepositoriesTest extends RepositoryContract {

	private static final String URI = capital.scalable.agent.BaseIT.mongoConnectionString();

	private static final String DATABASE = "agent_repository_contract_test";

	private static MongoClient client;

	private static MongoTemplate template;

	@BeforeAll
	static void connect() {
		client = MongoClients.create(URI + "/?serverSelectionTimeoutMS=1500");
		template = new MongoTemplate(client, DATABASE);
		template.getCollectionNames();
	}

	@AfterAll
	static void cleanUp() {
		if (client != null) {
			client.getDatabase(DATABASE).drop();
			client.close();
		}
	}

	@BeforeEach
	void startClean() {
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
