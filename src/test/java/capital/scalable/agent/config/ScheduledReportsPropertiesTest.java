package capital.scalable.agent.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A malformed schedule stops the launch, naming its key, rather than leaving a report silently
 * unscheduled.
 */
@DisplayName("the report schedule refuses a cron it cannot read")
class ScheduledReportsPropertiesTest {

	private static final String WEEKDAY_EIGHT = "0 0 8 * * MON-FRI";

	private static ScheduledReportsProperties with(String tick, Boolean pnlOn, String pnlCron,
			String marketCron) {
		return with(tick, pnlOn, Objects.isNull(pnlCron) ? null : List.of(pnlCron),
				Objects.isNull(marketCron) ? null : List.of(marketCron));
	}

	private static ScheduledReportsProperties with(String tick, Boolean pnlOn, List<String> pnlCron,
			List<String> marketCron) {
		return new ScheduledReportsProperties(tick,
				new ScheduledReportsProperties.Schedule(pnlOn, pnlCron),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.PortfolioSchedule(true, List.of(WEEKDAY_EIGHT),
						true),
				new ScheduledReportsProperties.Schedule(false, marketCron),
				new ScheduledReportsProperties.Schedule(true, List.of("0 0/30 6-23 * * MON-FRI")),
				new ScheduledReportsProperties.Schedule(false, null), null, null, null);
	}

	@Test
	@DisplayName("the shipped shape binds")
	void shippedShapeBinds() {
		ScheduledReportsProperties properties =
				with("0 * * * * *", true, "0 15 23 * * MON-FRI", "0 30 22 * * MON-FRI");

		assertThat(properties.pnl().isEnabled()).isTrue();
		assertThat(properties.portfolio().isResearched()).isTrue();
		assertThat(properties.market().isEnabled()).isFalse();
	}

	@Test
	@DisplayName("an unparsable cron is refused, naming the key")
	void refusesAnUnparsableCron() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", true, "15 23 * * MON-FRI", null))
				.withMessageContaining("agent.scheduled-reports.pnl.cron");
	}

	@Test
	@DisplayName("an enabled kind without a cron is refused")
	void refusesAnEnabledKindWithoutACron() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", true, List.of(), null))
				.withMessageContaining("agent.scheduled-reports.pnl.cron is required");
	}

	@Test
	@DisplayName("a disabled kind's cron is still checked, so switching it on is not when a typo surfaces")
	void checksADisabledKindsCron() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", true, WEEKDAY_EIGHT, "30 22 * * MON-FRI"))
				.withMessageContaining("agent.scheduled-reports.market.cron");
	}

	@Test
	@DisplayName("several crons in the list are each checked")
	void severalCrons() {
		assertThatCode(() -> with("0 * * * * *", true,
				List.of("0 45 7 * * MON-FRI", "0 5 23 * * MON-FRI"), null))
				.doesNotThrowAnyException();
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", true,
						List.of("0 45 7 * * MON-FRI", "5 23 * * MON-FRI"), null))
				.withMessageContaining("agent.scheduled-reports.pnl.cron");
	}

	private static ScheduledReportsProperties bind(Map<String, String> pnl) {
		Map<String, String> source = new HashMap<>(Map.of("agent.scheduled-reports.tick", "-"));
		for (String kind : List.of("pnl", "volume", "projection", "cash-flow", "portfolio",
				"market", "alerts", "earnings-reaction")) {
			source.put("agent.scheduled-reports." + kind + ".enabled", "false");
		}
		source.put("agent.scheduled-reports.portfolio.research", "false");
		source.put("agent.scheduled-reports.pnl.enabled", "true");
		pnl.forEach((key, value) -> source.put("agent.scheduled-reports.pnl." + key, value));
		return new Binder(new MapConfigurationPropertySource(source))
				.bind("agent.scheduled-reports", ScheduledReportsProperties.class).get();
	}

	@Test
	@DisplayName("a YAML list binds one cron per item, commas inside an item intact")
	void listBinds() {
		assertThat(bind(Map.of("cron[0]", "0 5,45 7 * * MON-FRI", "cron[1]", "0 5 23 * * MON-FRI"))
				.pnl().cron()).containsExactly("0 5,45 7 * * MON-FRI", "0 5 23 * * MON-FRI");
	}

	@Test
	@DisplayName("a bare string with a comma is split by the binder, and refused rather than run")
	void bareStringWithACommaIsRefused() {
		assertThatThrownBy(() -> bind(Map.of("cron", "0 5,45 7 * * MON-FRI")))
				.hasRootCauseInstanceOf(IllegalArgumentException.class)
				.rootCause()
				.hasMessageContaining("agent.scheduled-reports.pnl.cron = \"0 5\" is not a valid");
	}

	@Test
	@DisplayName("a disabled kind may leave its cron out")
	void allowsADisabledKindWithoutACron() {
		assertThatCode(() -> with("0 * * * * *", false, (String) null, null))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("the tick accepts Spring's disabled marker and refuses anything else unparsable")
	void tickTakesTheDisabledMarker() {
		assertThatCode(() -> with("-", true, WEEKDAY_EIGHT, null)).doesNotThrowAnyException();
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("every minute", true, WEEKDAY_EIGHT, null))
				.withMessageContaining("agent.scheduled-reports.tick");
	}

	@Test
	@DisplayName("a kind without enabled is refused, naming that kind's key")
	void refusesAMissingEnabledByName() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", null, WEEKDAY_EIGHT, null))
				.withMessageContaining("agent.scheduled-reports.pnl.enabled");
	}
}
