package capital.scalable.agent.schedule.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoBackedIT;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * When a database is configured, it must actually be used.
 *
 * <p>{@code @ConditionalOnMissingBean} resolves against whatever has been defined so far, so
 * configuration order decides the winner. If the in-memory fallback wins while MongoDB is
 * available, alert state is lost on every restart — and a fresh state re-announces every open
 * position. That failure looks like the agent working enthusiastically rather than like a bug.
 */
class MongoRepositoriesWinTest extends MongoBackedIT {

	@Autowired
	private AlertStateRepository alertState;

	@Autowired
	private CycleStateRepository cycleState;

	@Test
	@DisplayName("the persistent repository wins over the in-memory fallback")
	void persistentWins() {
		assertThat(this.alertState)
				.as("in-memory won while a database was configured; state would be lost on restart")
				.isInstanceOf(MongoAlertStateRepository.class);
		assertThat(this.cycleState).isInstanceOf(MongoCycleStateRepository.class);
	}

	@Test
	@DisplayName("exactly one implementation of each is present")
	void exactlyOneEach(@Autowired org.springframework.context.ApplicationContext context) {
		assertThat(context.getBeansOfType(AlertStateRepository.class)).hasSize(1);
		assertThat(context.getBeansOfType(CycleStateRepository.class)).hasSize(1);
	}

}
