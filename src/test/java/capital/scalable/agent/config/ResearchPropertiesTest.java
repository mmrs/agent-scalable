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
class ResearchPropertiesTest {

	private static final String WEEKDAY_EIGHT = "0 0 8 * * MON-FRI";

	private static ResearchProperties with(String tick, Boolean marketOn, String marketCron) {
		return with(tick, marketOn, Objects.isNull(marketCron) ? null : List.of(marketCron));
	}

	private static ResearchProperties with(String tick, Boolean marketOn, List<String> marketCron) {
		return new ResearchProperties(tick,
				new ResearchProperties.PortfolioSchedule(true, List.of(WEEKDAY_EIGHT)),
				new ResearchProperties.Schedule(marketOn, marketCron), null, null, null);
	}

	@Test
	@DisplayName("the shipped shape binds")
	void shippedShapeBinds() {
		ResearchProperties properties = with("0 * * * * *", true, "0 30 22 * * MON-FRI");

		assertThat(properties.market().isEnabled()).isTrue();
	}

	@Test
	@DisplayName("an unparsable cron is refused, naming the key")
	void refusesAnUnparsableCron() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", true, "15 23 * * MON-FRI"))
				.withMessageContaining("agent.research.market.cron");
	}

	@Test
	@DisplayName("an enabled kind without a cron is refused")
	void refusesAnEnabledKindWithoutACron() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", true, List.of()))
				.withMessageContaining("agent.research.market.cron is required");
	}

	@Test
	@DisplayName("a disabled kind's cron is still checked, so switching it on is not when a typo surfaces")
	void checksADisabledKindsCron() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", false, "30 22 * * MON-FRI"))
				.withMessageContaining("agent.research.market.cron");
	}

	@Test
	@DisplayName("several crons in the list are each checked")
	void severalCrons() {
		assertThatCode(() -> with("0 * * * * *", true,
				List.of("0 45 7 * * MON-FRI", "0 5 23 * * MON-FRI"))).doesNotThrowAnyException();
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", true,
						List.of("0 45 7 * * MON-FRI", "5 23 * * MON-FRI")))
				.withMessageContaining("agent.research.market.cron");
	}

	private static ResearchProperties bind(Map<String, String> market) {
		Map<String, String> source = new HashMap<>(Map.of("agent.research.tick", "-"));
		for (String kind : List.of("portfolio", "market")) {
			source.put("agent.research." + kind + ".enabled", "false");
		}
		source.put("agent.research.portfolio.research", "false");
		source.put("agent.research.market.enabled", "true");
		market.forEach((key, value) -> source.put("agent.research.market." + key, value));
		return new Binder(new MapConfigurationPropertySource(source))
				.bind("agent.research", ResearchProperties.class).get();
	}

	@Test
	@DisplayName("a YAML list binds one cron per item, commas inside an item intact")
	void listBinds() {
		assertThat(bind(Map.of("cron[0]", "0 5,45 7 * * MON-FRI", "cron[1]", "0 5 23 * * MON-FRI"))
				.market().cron()).containsExactly("0 5,45 7 * * MON-FRI", "0 5 23 * * MON-FRI");
	}

	@Test
	@DisplayName("a bare string with a comma is split by the binder, and refused rather than run")
	void bareStringWithACommaIsRefused() {
		assertThatThrownBy(() -> bind(Map.of("cron", "0 5,45 7 * * MON-FRI")))
				.hasRootCauseInstanceOf(IllegalArgumentException.class)
				.rootCause()
				.hasMessageContaining("agent.research.market.cron = \"0 5\" is not a valid");
	}

	@Test
	@DisplayName("a disabled kind may leave its cron out")
	void allowsADisabledKindWithoutACron() {
		assertThatCode(() -> with("0 * * * * *", false, (String) null)).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("the tick accepts Spring's disabled marker and refuses anything else unparsable")
	void tickTakesTheDisabledMarker() {
		assertThatCode(() -> with("-", true, WEEKDAY_EIGHT)).doesNotThrowAnyException();
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("every minute", true, WEEKDAY_EIGHT))
				.withMessageContaining("agent.research.tick");
	}

	@Test
	@DisplayName("a kind without enabled is refused, naming that kind's key")
	void refusesAMissingEnabledByName() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with("0 * * * * *", null, WEEKDAY_EIGHT))
				.withMessageContaining("agent.research.market.enabled");
	}
}
