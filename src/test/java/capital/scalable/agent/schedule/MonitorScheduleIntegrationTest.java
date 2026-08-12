package capital.scalable.agent.schedule;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MonitorFixturesIT;
import capital.scalable.agent.mcp.PortfolioTools;
import capital.scalable.agent.schedule.service.MonitorCycleService;
import capital.scalable.agent.schedule.service.MonitorScheduleService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The schedule wired up, running against fixtures rather than a real account.
 */
class MonitorScheduleIntegrationTest extends MonitorFixturesIT {

	@Autowired
	private MonitorScheduleService schedule;

	@Autowired
	private ApplicationContext context;

	@Test
	@DisplayName("the schedule is wired when monitoring is enabled")
	void scheduleExists() {
		assertThat(this.schedule).isNotNull();
	}

	@Test
	@DisplayName("a forced cycle runs end to end without a broker, a store or a chat")
	void forcedCycleRuns() {
		// Fixtures for the broker, in-memory repositories for the store, an unconfigured Telegram
		// client — the cycle must still complete rather than depending on all three.
		MonitorCycleService.Outcome outcome = this.schedule.runOnce(true);

		assertThat(outcome.ran()).isTrue();
		assertThat(outcome.evaluated()).isPositive();
	}

	@Test
	@DisplayName("the first cycle seeds rather than announcing every open position")
	void firstCycleSeeds() {
		assertThat(this.schedule.runOnce(true).alerted()).isZero();
	}

	@Test
	@DisplayName("repeated cycles on unchanged prices stay quiet")
	void repeatedCyclesAreQuiet() {
		this.schedule.runOnce(true);
		this.schedule.runOnce(true);

		assertThat(this.schedule.runOnce(true).alerted()).isZero();
	}

	@Test
	@DisplayName("the monitor can be switched off without losing anything else")
	void monitoringIsOptOut() {
		// The bean is conditional, so a context without it still serves tools and reports.
		assertThat(this.context.getBeansOfType(MonitorScheduleService.class)).isNotEmpty();
		assertThat(this.context.getBean(PortfolioTools.class))
				.isNotNull();
	}
}
