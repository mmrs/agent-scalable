package capital.scalable.agent.schedule.service;

import org.springframework.data.mongodb.UncategorizedMongoDbException;
import org.bson.BsonDocument;
import com.mongodb.bulk.WriteConcernError;
import com.mongodb.ServerAddress;
import com.mongodb.MongoWriteConcernException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.schedule.exception.StoreUnavailableException;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.schedule.repository.AlertStateDocumentRepository;
import capital.scalable.agent.schedule.repository.MongoAlertStateRepository;

import static org.mockito.Mockito.doThrow;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * A store outage must not turn into the same alerts arriving every cycle. That is how an agent
 * gets muted, and a muted agent is worse than a stopped one because it looks fine.
 */
class AlertJournalServiceTest {
	private static final String DATABASE = "agent_alert_journal_test";

	private static MongoTestSupport.Handle mongo;

	private static AlertStateRepository alertState;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		alertState = new MongoAlertStateRepository(
				mongo.repository(AlertStateDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.emptyDatabase();
	}


	private static Verdict verdict() {
		return new Verdict("US0378331005", "Test Co", "TST", Action.SELL, false,
				BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN,
				BigDecimal.ONE, new BigDecimal("12.0"), new BigDecimal("7.0"),
				new BigDecimal("-10.0"), null, null, null, Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	/** A repository that fails on whichever half the test is about. */
	private static final class Failing implements AlertStateRepository {

		private final boolean onLoad;

		private Failing(boolean onLoad) {
			this.onLoad = onLoad;
		}

		@Override
		public AlertState load() {
			if (this.onLoad) {
				throw new IllegalStateException("connection refused");
			}
			return AlertState.of(Map.of());
		}

		@Override
		public void save(AlertState state) {
			throw new IllegalStateException("connection refused");
		}
	}

	@Test
	@DisplayName("an unreadable store stops the cycle rather than looking like a clean slate")
	void unreadableStoreStopsTheCycle() {
		// Treating an unreadable store as "nothing was ever alerted" would re-report every open
		// position at once.
		assertThatExceptionOfType(StoreUnavailableException.class)
				.isThrownBy(() -> new AlertJournalService(new Failing(true)).begin())
				.satisfies(ex -> assertThat(ex.getMessage()).contains("reported again"));
	}

	@Test
	@DisplayName("nothing is delivered when the new state cannot be saved")
	void nothingIsSentIfNothingCanBeRecorded() {
		List<Verdict> delivered = new ArrayList<>();

		assertThatExceptionOfType(StoreUnavailableException.class).isThrownBy(() ->
				new AlertJournalService(new Failing(false))
						.commit(AlertState.of(Map.of()), List.of(verdict()), List.of(verdict()), delivered::addAll));

		// The important half: the failure is loud *and* nothing was sent, so the next successful
		// cycle sends it once rather than twice.
		assertThat(delivered).isEmpty();
	}

	@Test
	@DisplayName("state is persisted before anything is delivered")
	void persistenceHappensFirst() {
		List<String> order = new ArrayList<>();
		AlertStateRepository recording = mock(AlertStateRepository.class);
		doAnswer(invocation -> {
			order.add("saved");
			return null;
		}).when(recording).save(any());

		new AlertJournalService(recording).commit(AlertState.of(Map.of()), List.of(verdict()),
				List.of(verdict()), emitted -> order.add("delivered"));

		assertThat(order).containsExactly("saved", "delivered");
	}

	@Test
	@DisplayName("a healthy store delivers exactly what was recorded")
	void healthyStoreDelivers() {
		AlertStateRepository repository = alertState;
		AlertJournalService journal = new AlertJournalService(repository);
		List<Verdict> delivered = new ArrayList<>();

		AlertState state = journal.begin();
		state.record(new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("12.0"));
		journal.commit(state, List.of(verdict()), List.of(verdict()), delivered::addAll);

		assertThat(delivered).hasSize(1);
		assertThat(repository.load().last(new AlertKey("US0378331005", AlertKey.Kind.SELL)))
				.hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("12.0"));
	}

	@Test
	@DisplayName("a delivery failure does not undo the record, so the alert is not repeated")
	void deliveryFailureLeavesTheRecordStanding() {
		// Telegram being down should not cause the same alert tomorrow. The record stands; the
		// message is lost. That trade-off is deliberate — a missed alert is recoverable by
		// looking at the report, a repeating one trains the user to ignore alerts.
		AlertStateRepository repository = alertState;
		AlertJournalService journal = new AlertJournalService(repository);

		AlertState state = journal.begin();
		state.record(new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("12.0"));

		assertThatExceptionOfType(RuntimeException.class).isThrownBy(() ->
				journal.commit(state, List.of(verdict()), List.of(verdict()), emitted -> {
					throw new IllegalStateException("telegram unreachable");
				}));

		assertThat(repository.load().last(new AlertKey("US0378331005", AlertKey.Kind.SELL))).isPresent();
	}

	/**
	 * The persist-first rule protects a delivery. With no delivery there is nothing to protect.
	 *
	 * <p>A replication timeout on a housekeeping write would otherwise stop the cycle and raise
	 * MONITOR DOWN, reporting that it "could not record 0 alert(s) before sending".
	 */
	@Test
	@DisplayName("a failed save with nothing to send does not stop the cycle")
	void aQuietCycleSurvivesAFailedSave() {
		AlertStateRepository failing = new AlertStateRepository() {

			@Override
			public AlertState load() {
				return AlertState.empty();
			}

			@Override
			public void save(AlertState state) {
				throw new IllegalStateException("waiting for replication timed out");
			}
		};
		List<String> delivered = new ArrayList<>();

		assertThatCode(() -> new AlertJournalService(failing)
				.commit(AlertState.empty(), List.of(), List.<String>of(), delivered::addAll))
				.as("nothing was due to be sent, so nothing could have been sent twice")
				.doesNotThrowAnyException();
		assertThat(delivered).isEmpty();
	}

	@Test
	@DisplayName("a failed save with something to send still stops, and sends nothing")
	void aFailedSaveStillGuardsARealDelivery() {
		AlertStateRepository failing = new AlertStateRepository() {

			@Override
			public AlertState load() {
				return AlertState.empty();
			}

			@Override
			public void save(AlertState state) {
				throw new IllegalStateException("waiting for replication timed out");
			}
		};
		List<String> delivered = new ArrayList<>();

		assertThatThrownBy(() -> new AlertJournalService(failing)
				.commit(AlertState.empty(), List.of(), List.of("an alert"), delivered::addAll))
				.isInstanceOf(StoreUnavailableException.class);
		assertThat(delivered)
				.as("sending before recording would repeat it every cycle")
				.isEmpty();
	}

	@Test
	@DisplayName("a state written but not confirmed still delivers: the next cycle would read it as told")
	void unconfirmedWriteStillDelivers() {
		AlertStateRepository unconfirmed = mock(AlertStateRepository.class);
		doThrow(new UncategorizedMongoDbException("waiting for replication timed out",
				new MongoWriteConcernException(new WriteConcernError(64, "WriteConcernFailed", "timed out",
						new BsonDocument()), null, new ServerAddress(), List.of()))).when(unconfirmed).save(any());
		List<String> delivered = new ArrayList<>();

		assertThat(new AlertJournalService(unconfirmed)
				.commit(AlertState.empty(), List.of(), List.of("an alert"), delivered::addAll)).isTrue();
		assertThat(delivered).containsExactly("an alert");
	}
}
