package capital.scalable.agent.schedule.config;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.AgentProperties;

import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The global-zone claim, verified: the customizer must hand the scheduler a clock in the
 * market-hours zone, because that clock's zone is what a zoneless {@code CronTrigger} evaluates
 * in. Without this, every cron silently runs in UTC and the plan is off by the offset.
 */
class SchedulerZoneTest {

	@Test
	@DisplayName("the scheduler clock carries the market-hours zone, the agent's one civil zone")
	void schedulerClockCarriesTheScheduleZone() {
		AgentProperties properties = new AgentProperties(null, null, null,
				new AgentProperties.MarketHoursProperties("Europe/Berlin", null, null, List.of(DayOfWeek.MONDAY)),
				new AgentProperties.ScheduleProperties(Duration.ofMinutes(15)), null, null, null);

		ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
		new ScheduleConfiguration()
				.schedulerZone(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), properties)
				.customize(scheduler);

		assertThat(scheduler.getClock().getZone()).isEqualTo(ZoneId.of("Europe/Berlin"));
	}
}
