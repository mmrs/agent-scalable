package capital.scalable.agent.schedule.repository;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The property the whole persistence layer exists for: what the agent has already said must
 * outlive the process that said it.
 *
 * <p>Written as two independent clients over one database rather than one long-lived object,
 * because an in-process cache would make this pass while the stored document stayed empty — which
 * is exactly the class of failure the wiring bug turned out to be.
 */
@DisplayName("alert state survives a restart")
class AlertStateSurvivesRestartTest {

	private static final String DATABASE = "agent_restart_survival_test";

	/** One handle per simulated process, all closed at the end. */
	private static final List<MongoTestSupport.Handle> PROCESSES = new ArrayList<>();

	@AfterAll
	static void cleanUp() {
		PROCESSES.forEach(MongoTestSupport.Handle::close);
		PROCESSES.clear();
	}

	/** A repository over its own client and template, as a fresh process would have. */
	private static AlertStateRepository freshProcess() {
		MongoTestSupport.Handle handle = MongoTestSupport.connectTo(DATABASE);
		PROCESSES.add(handle);
		return new MongoAlertStateRepository(
				handle.repository(AlertStateDocumentRepository.class));
	}

	private static void startFromEmpty() {
		MongoTestSupport.Handle handle = MongoTestSupport.connectTo(DATABASE);
		PROCESSES.add(handle);
		handle.emptyDatabase();
	}

	@Test
	@DisplayName("what one process recorded, the next one reads")
	void survivesAcrossProcesses() {
		startFromEmpty();

		AlertStateRepository first = freshProcess();
		AlertState state = first.load();
		state.record(new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("12.8"));
		first.save(state);

		// A completely separate repository and template, as after a restart.
		AlertState reloaded = freshProcess().load();

		assertThat(reloaded.isFresh())
				.as("the second process saw a clean slate; it would re-seed and forget everything said")
				.isFalse();
		assertThat(reloaded.last(new AlertKey("US0378331005", AlertKey.Kind.SELL)))
				.hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("12.8"));
	}

	@Test
	@DisplayName("a restart does not resurrect a reading that was pruned")
	void prunedStaysPruned() {
		startFromEmpty();

		AlertStateRepository first = freshProcess();
		first.save(AlertState.of(Map.of(
				new AlertKey("A", AlertKey.Kind.SELL), new BigDecimal("5"),
				new AlertKey("B", AlertKey.Kind.SELL), new BigDecimal("6"))));

		AlertState afterPrune = first.load();
		afterPrune.forget(new AlertKey("B", AlertKey.Kind.SELL));
		first.save(afterPrune);

		assertThat(freshProcess().load().last(new AlertKey("B", AlertKey.Kind.SELL))).isEmpty();
	}

	@Test
	@DisplayName("an empty state is stored as empty, not as absent")
	void emptyIsDistinctFromUnwritten() {
		startFromEmpty();

		AlertStateRepository repository = freshProcess();
		repository.save(AlertState.of(Map.of()));

		// Written-and-empty must not read back as never-written: the first would re-seed the
		// whole portfolio, the second is simply a portfolio with nothing to remember.
		assertThat(freshProcess().load().isFresh()).isFalse();
	}
}
