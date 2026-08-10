package capital.scalable.agent.schedule.repository;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * When a database is configured, it must actually be used.
 *
 * <p>{@code @ConditionalOnMissingBean} resolves against whatever has been defined so far, so
 * configuration order decides the winner. If the in-memory fallback wins while MongoDB is
 * available, alert state is lost on every restart — and a fresh state re-announces every open
 * position. That failure looks like the agent working enthusiastically rather than like a bug.
 */
@SpringBootTest(
		classes = capital.scalable.agent.AgentServerApplication.class,
		webEnvironment = SpringBootTest.WebEnvironment.MOCK,
		properties = {
				"agent.security.token=test-token-that-is-long-enough-32ch",
				// Deliberately NOT a fixture run: a fixture run correctly refuses to persist, so
				// setting fixtures here would test the opposite of what this class is about. The
				// broker is never called — the monitor is off and only repositories are read.
				"agent.broker.fixtures=",
				"agent.monitor.enabled=false",
		})
class MongoRepositoriesWinTest {

	private static boolean reachable;

	@BeforeAll
	static void probe() {
		try (MongoClient client = MongoClients.create(
				capital.scalable.agent.BaseIT.mongoConnectionString() + "/?serverSelectionTimeoutMS=1500")) {
			client.getDatabase("admin").listCollectionNames().first();
			reachable = capital.scalable.agent.BaseIT.mongoAvailable();
		}
		catch (RuntimeException ex) {
			reachable = false;
		}
	}

	@DynamicPropertySource
	static void mongo(DynamicPropertyRegistry registry) {
		registry.add("spring.mongodb.uri",
				() -> capital.scalable.agent.BaseIT.mongoConnectionString() + "/agent_wiring_check");
	}

	@Autowired
	private AlertStateRepository alertState;

	@Autowired
	private CycleStateRepository cycleState;

	@Test
	@DisplayName("the persistent repository wins over the in-memory fallback")
	void persistentWins() {
		assumeTrue(reachable, "no MongoDB — cannot check which implementation was chosen");

		assertThat(this.alertState)
				.as("in-memory won while a database was configured; state would be lost on restart")
				.isInstanceOf(MongoAlertStateRepository.class);
		assertThat(this.cycleState).isInstanceOf(MongoCycleStateRepository.class);
	}

	@Test
	@DisplayName("exactly one implementation of each is present")
	void exactlyOneEach(@Autowired org.springframework.context.ApplicationContext context) {
		assumeTrue(reachable, "no MongoDB");

		assertThat(context.getBeansOfType(AlertStateRepository.class)).hasSize(1);
		assertThat(context.getBeansOfType(CycleStateRepository.class)).hasSize(1);
	}

}
