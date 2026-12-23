package capital.scalable.agent.config;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("an ingest cadence may not fire closer together than its protected floor")
class IngestCadenceFloorTest {

	private static final Map<String, Duration> FLOORS = Map.of(
			"agent.ingest-floor.snapshot", Duration.ofSeconds(30),
			"agent.ingest-floor.session", Duration.ofMinutes(1),
			"agent.ingest-floor.transactions", Duration.ofMinutes(2));

	private static void check(Map<String, String> crons) {
		IngestCadenceFloor.check(crons::get, FLOORS::get);
	}

	@Test
	@DisplayName("the shipped cadences are above their floors")
	void shippedDefaultsPass() {
		assertThatCode(() -> check(Map.of(
				"agent.ingest.snapshot.cron", "0 * * * * *",
				"agent.ingest.transactions.cron", "0 */10 * * * *",
				"agent.ingest.session.cron", "0 */15 * * * *"))).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("every second is refused, naming the key and the floor it breaks")
	void tooFastIsRefused() {
		assertThatThrownBy(() -> check(Map.of("agent.ingest.snapshot.cron", "* * * * * *")))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("agent.ingest.snapshot.cron")
				.hasMessageContaining("agent.ingest-floor.snapshot");
	}

	@Test
	@DisplayName("an uneven cron is judged by its closest pair, not its average")
	void unevenCronIsJudgedByItsClosestPair() {
		// 0 and 5 seconds past each minute: 5s apart, then 55s.
		assertThatThrownBy(() -> check(Map.of("agent.ingest.snapshot.cron", "0,5 * * * * *")))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("exactly the floor passes, one second under does not")
	void theBoundary() {
		assertThatCode(() -> check(Map.of("agent.ingest.transactions.cron", "0 */2 * * * *")))
				.doesNotThrowAnyException();
		assertThatThrownBy(() -> check(Map.of("agent.ingest.transactions.cron", "0 */1 * * * *")))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("a switched-off cadence has no firings to be too close")
	void offPasses() {
		assertThatCode(() -> check(Map.of("agent.ingest.snapshot.cron", "-"))).doesNotThrowAnyException();
		assertThat(CronCadence.shortest("-")).isNull();
	}
}
