package capital.scalable.agent.schedule.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Mongo adapters are the only repository implementations in the context.
 *
 * <p>The in-memory fallback is retired, so anything else wired here would be a regression:
 * alert state lost on every restart, and a fresh state re-announcing every open position.
 * That failure looks like the agent working enthusiastically rather than like a bug.
 */
class MongoRepositoriesWinTest extends MongoBackedIT {

	@Autowired
	private AlertStateRepository alertState;

	@Autowired
	private CycleStateRepository cycleState;

	@Test
	@DisplayName("the wired repositories are the Mongo adapters")
	void persistentWins() {
		assertThat(this.alertState)
				.as("a non-Mongo repository was wired; state would be lost on restart")
				.isInstanceOf(MongoAlertStateRepository.class);
		assertThat(this.cycleState).isInstanceOf(MongoCycleStateRepository.class);
	}

	@Test
	@DisplayName("exactly one implementation of each is present")
	void exactlyOneEach(@Autowired ApplicationContext context) {
		assertThat(context.getBeansOfType(AlertStateRepository.class)).hasSize(1);
		assertThat(context.getBeansOfType(CycleStateRepository.class)).hasSize(1);
	}

}
