package capital.scalable.agent.schedule.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The MongoDB implementations, held to the shared {@link RepositoryContract}.
 *
 * <p>Runs against {@code BaseIT}'s container and <em>fails</em> when there is none: an unverified
 * persistence contract must not read as a passing one.
 *
 * <p>Uses a throwaway database dropped afterwards, so it can never touch real agent state.
 */
@DisplayName("MongoDB repositories")
class MongoRepositoriesTest extends RepositoryContract {

	private static final String DATABASE = "agent_repository_contract_test";

	private static MongoTestSupport.Handle mongo;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void startClean() {
		mongo.emptyDatabase();
	}

	@Override
	protected AlertStateRepository alertState() {
		return new MongoAlertStateRepository(mongo.repository(AlertStateDocumentRepository.class));
	}

	@Test
	@DisplayName("saving writes the array shape — separate isin, action and value fields")
	void savedShapeHasSeparateFields() {
		MongoAlertStateRepository repository = new MongoAlertStateRepository(
				mongo.repository(AlertStateDocumentRepository.class));
		repository.save(AlertState.of(
				Map.of(new AlertKey("IE00B4L5Y983", AlertKey.Kind.SELL), new BigDecimal("12.5"))));

		Document stored = mongo.template().findById("current", Document.class, "alert_state");
		assertThat(stored).isNotNull();
		List<Document> readings = stored.getList("readings", Document.class);
		assertThat(readings).hasSize(1);
		assertThat(readings.get(0).getString("isin")).isEqualTo("IE00B4L5Y983");
		assertThat(readings.get(0).getString("action")).isEqualTo("SELL");
	}

	@Override
	protected CycleStateRepository cycleState() {
		return new MongoCycleStateRepository(
				mongo.repository(CycleStateDocumentRepository.class));
	}

	@Override
	protected ExtremeStateRepository extremeState() {
		return new MongoExtremeStateRepository(
				mongo.repository(ExtremeStateDocumentRepository.class));
	}
}
