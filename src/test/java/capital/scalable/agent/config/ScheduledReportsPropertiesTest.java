package capital.scalable.agent.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * A malformed schedule stops the launch, naming its key, rather than leaving a report silently
 * unscheduled.
 */
@DisplayName("the report schedule refuses a cron it cannot read")
class ScheduledReportsPropertiesTest {

	private static final String WEEKDAY_EIGHT = "0 0 8 * * MON-FRI";

	private static ScheduledReportsProperties with(String tick, Boolean pnlOn, String pnlCron,
			String marketCron) {
		return new ScheduledReportsProperties(tick,
				new ScheduledReportsProperties.Schedule(pnlOn, pnlCron),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.Schedule(false, null),
				new ScheduledReportsProperties.PortfolioSchedule(true, WEEKDAY_EIGHT, true),
				new ScheduledReportsProperties.Schedule(false, marketCron),
				new ScheduledReportsProperties.Schedule(true, "0 0/30 6-23 * * MON-FRI"));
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
				.isThrownBy(() -> with("0 * * * * *", true, " ", null))
				.withMessageContaining("agent.scheduled-reports.pnl.cron");
	}

	@Test
	@DisplayName("a disabled kind's cron is still checked, so switching it on is not when a typo surfaces")
	void checksADisabledKindsCron() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", true, WEEKDAY_EIGHT, "30 22 * * MON-FRI"))
				.withMessageContaining("agent.scheduled-reports.market.cron");
	}

	@Test
	@DisplayName("a disabled kind may leave its cron out")
	void allowsADisabledKindWithoutACron() {
		assertThatCode(() -> with("0 * * * * *", false, null, null)).doesNotThrowAnyException();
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
