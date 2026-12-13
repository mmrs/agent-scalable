package capital.scalable.agent.schedule;

import java.io.IOException;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.schedule.service.EarningsCalendarScheduleService;
import capital.scalable.agent.schedule.service.EarningsScheduleService;
import capital.scalable.agent.schedule.service.MonitorScheduleService;
import capital.scalable.agent.schedule.service.ReportScheduleService;
import capital.scalable.agent.schedule.service.TradeHistorySyncScheduleService;

import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The cron plan is configuration on one side and annotations on the other, and a typo in
 * either is silent at compile time: an unparseable expression or a dangling placeholder only
 * fails when the scheduler first initialises. This pins both halves together.
 */
class CronPlanTest {

	/** Ticker method → the configuration key its annotation must reference. */
	private static final Map<Class<?>, String> PLAN = Map.of(
			MonitorScheduleService.class, "agent.monitor.cron",
			TradeHistorySyncScheduleService.class, "agent.broker.history-sync-cron",
			EarningsScheduleService.class, "agent.earnings.cron",
			EarningsCalendarScheduleService.class, "agent.earnings.calendar.cron",
			ReportScheduleService.class, "agent.scheduled-reports.tick");

	/** The report kinds' own crons, read by the tick rather than by an annotation. */
	private static final java.util.List<String> REPORT_CRONS = java.util.List.of(
			"agent.scheduled-reports.pnl.cron", "agent.scheduled-reports.volume.cron",
			"agent.scheduled-reports.projection.cron", "agent.scheduled-reports.cash-flow.cron",
			"agent.scheduled-reports.portfolio.cron", "agent.scheduled-reports.market.cron",
			"agent.scheduled-reports.alerts.cron",
			"agent.scheduled-reports.earnings-reaction.cron");

	@Test
	@DisplayName("every ticker's annotation references its configured cron key, zoneless")
	void annotationsReferenceTheirKeys() {
		PLAN.forEach((service, key) -> {
			Scheduled scheduled = theOneScheduledMethod(service);
			assertThat(scheduled.cron())
					.as("%s schedules from configuration", service.getSimpleName())
					.isEqualTo("${" + key + "}");
			// The zone comes from the scheduler's clock — set once in ScheduleConfiguration —
			// so no annotation may carry its own.
			assertThat(scheduled.zone())
					.as("%s must not carry a zone of its own", service.getSimpleName())
					.isEmpty();
		});
	}

	@Test
	@DisplayName("every configured cron expression parses")
	void configuredExpressionsParse() throws IOException {
		YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
		// The internal schedules are fixed in application.yaml, the rest ship in the seed.
		yaml.setResources(new ClassPathResource("application.yaml"),
				new ClassPathResource("settings-seed.yaml"));
		var properties = yaml.getObject();
		assertThat(properties).isNotNull();

		for (String key : PLAN.values()) {
			String expression = properties.getProperty(key);
			assertThat(expression).as("%s is declared in the yaml or the seed", key).isNotBlank();
			assertThat(CronExpression.isValidExpression(expression))
					.as("%s = \"%s\" parses as cron", key, expression)
					.isTrue();
		}
		// A report kind's cron is a list, one expression per item: a bare string would bind split
		// at its commas.
		for (String key : REPORT_CRONS) {
			assertThat(properties.getProperty(key)).as("%s is a list, not a bare string", key)
					.isNull();
			assertThat(properties.getProperty(key + "[0]"))
					.as("%s is declared in the yaml or the seed", key).isNotBlank();
			for (int i = 0; properties.containsKey(key + "[" + i + "]"); i++) {
				String expression = properties.getProperty(key + "[" + i + "]");
				assertThat(CronExpression.isValidExpression(expression))
						.as("%s[%d] = \"%s\" parses as cron", key, i, expression)
						.isTrue();
			}
		}
	}

	private static Scheduled theOneScheduledMethod(Class<?> service) {
		Scheduled[] found = java.util.Arrays.stream(service.getDeclaredMethods())
				.map(method -> method.getAnnotation(Scheduled.class))
				.filter(java.util.Objects::nonNull)
				.toArray(Scheduled[]::new);
		assertThat(found).as("%s has exactly one scheduled method", service.getSimpleName())
				.hasSize(1);
		return found[0];
	}
}
