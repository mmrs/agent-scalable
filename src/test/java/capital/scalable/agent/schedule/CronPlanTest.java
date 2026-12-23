package capital.scalable.agent.schedule;

import java.io.IOException;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.SettingsCatalogue;
import capital.scalable.agent.ingest.service.IngestSchedulerService;
import capital.scalable.agent.schedule.service.EarningsCalendarScheduleService;
import capital.scalable.agent.schedule.service.EarningsScheduleService;
import capital.scalable.agent.schedule.service.ResearchScheduleService;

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
			EarningsScheduleService.class, "agent.earnings.cron",
			EarningsCalendarScheduleService.class, "agent.earnings.calendar.cron",
			ResearchScheduleService.class, "agent.research.tick");

	/** The ingest cadences: read live by the trigger, so no annotation carries them. */
	private static final java.util.List<String> LIVE_CRONS = java.util.List.of(
			IngestSchedulerService.SNAPSHOT_CRON, IngestSchedulerService.TRANSACTIONS_CRON,
			IngestSchedulerService.SESSION_CRON);

	/** The briefs' own crons, read by the tick rather than by an annotation. */
	private static final java.util.List<String> REPORT_CRONS = java.util.List.of(
			"agent.research.portfolio.cron", "agent.research.market.cron");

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
	@DisplayName("every ingest cadence is a live setting, so a console change applies without a restart")
	void ingestCadencesAreLive() {
		assertThat(LIVE_CRONS).isNotEmpty().allMatch(SettingsCatalogue::isLive);
		assertThat(LIVE_CRONS).as("a live cadence is not also an annotation")
				.doesNotContainAnyElementsOf(PLAN.values());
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

		java.util.List<String> keys = new java.util.ArrayList<>(PLAN.values());
		keys.addAll(LIVE_CRONS);
		for (String key : keys) {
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
