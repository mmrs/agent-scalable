package capital.scalable.agent.schedule.service;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.model.PowerSource;

import static org.assertj.core.api.Assertions.assertThat;

class ShutdownNoticeServiceTest {

	private static final PowerReading MAINS = new PowerReading(PowerSource.MAINS, 80);

	private static final PowerReading BATTERY = new PowerReading(PowerSource.BATTERY, 62);

	@Test
	@DisplayName("names the uptime and the host's power state")
	void carriesBothReadings() {
		String text = ShutdownNoticeService.compose(Duration.ofMinutes(462), BATTERY);

		assertThat(text)
				.contains("AGENT STOPPING")
				.contains("up 7h 42m")
				.contains("on battery, at 62%")
				.contains("Nothing is monitored until it is back.");
	}

	@Test
	@DisplayName("infers nothing about why it is stopping")
	void doesNotGuessTheCause() {
		// The agent is never told why it was stopped. On battery all but names the host's own
		// power-off, and saying so would be the editorialising the reporting rules forbid.
		String text = ShutdownNoticeService.compose(Duration.ofHours(2), BATTERY);

		assertThat(text)
				.doesNotContain("likely").doesNotContain("probably")
				.doesNotContain("shutdown").doesNotContain("restart");
	}

	@Test
	@DisplayName("a host that will not say drops the clause rather than guessing")
	void unknownPowerIsOmitted() {
		String text = ShutdownNoticeService.compose(Duration.ofHours(1), PowerReading.unknown());

		assertThat(text).contains("up 1h 0m").doesNotContain("host");
	}

	@Test
	@DisplayName("a context that never became ready still says something")
	void noUptimeStillSends() {
		// A failed boot closes the context without an ApplicationReadyEvent, so there is no
		// start instant to measure from. The notice must still be worth sending.
		String text = ShutdownNoticeService.compose(null, MAINS);

		assertThat(text).contains("AGENT STOPPING").doesNotContain("up ");
	}

	@Test
	@DisplayName("minutes read as minutes below the hour")
	void shortRuns() {
		assertThat(ShutdownNoticeService.compose(Duration.ofMinutes(9), MAINS)).contains("up 9m");
		assertThat(ShutdownNoticeService.compose(Duration.ofSeconds(20), MAINS))
				.contains("up less than a minute");
	}
}
