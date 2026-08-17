package capital.scalable.agent.chat.service;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBandService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The desktop banner reads exactly as it does today.
 *
 * <p>Frozen from the retiring implementation's own {@code Alert.local_text}
 * ({@code tests/baselines/alerts/local_text.json}).
 *
 * <p>This is the text with nothing withheld — euro amounts, share counts, cost basis — because it
 * is drawn on the user's own screen, so it is the one alert surface where a wrong figure is both
 * visible and consequential.
 *
 * <p>The cases that matter are the ones around the move phrase: a first alert has no prior reading
 * and must say nothing about movement, a re-alert that did not move must say nothing either, and
 * the two directions must not be confused. All three would look plausible while being wrong.
 */
class LocalAlertTextParityTest {

	private static final Path BASELINE =
			Path.of("tests", "baselines", "alerts", "local_text.json");

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private record Case(String name, JsonNode entry) {
		@Override
		public String toString() {
			return this.name;
		}
	}

	private static JsonNode root() throws Exception {
		return MAPPER.readTree(Files.readString(BASELINE));
	}

	private static List<Case> section(String name) throws Exception {
		JsonNode node = root().get(name);
		List<Case> cases = new ArrayList<>();
		node.propertyNames().forEach(key -> cases.add(new Case(key, node.get(key))));
		return cases;
	}

	static List<Case> verdicts() throws Exception {
		return section("verdicts");
	}

	static List<Case> moves() throws Exception {
		return section("moves");
	}

	/** Rebuilt from the case name, since the baseline records the rendering rather than the input. */
	private static Verdict verdictFor(String name) {
		return switch (name) {
			case "buy", "buy-re-alert" -> verdict(Action.BUY, "Intel Corp", "INTC",
					dec("10"), dec("9.87"), dec("11.28"), dec("-14.10"), dec("-12.5"));
			case "no-ticker" -> verdict(Action.SELL, "Alphabet A", null,
					dec("27"), dec("101.86"), dec("89.53"), dec("332.91"), dec("13.77"));
			case "single-share" -> verdict(Action.SELL, "Alphabet A", "GOOGL",
					dec("1"), dec("250.00"), dec("200.00"), dec("50.00"), dec("25.0"));
			case "no-cost-basis" -> verdict(Action.HOLD, "Alphabet A", "GOOGL",
					dec("5"), dec("12.34"), null, null, null);
			case "sell-re-alert-down" -> verdict(Action.SELL, "Alphabet A", "GOOGL",
					dec("27"), dec("101.86"), dec("89.53"), dec("332.91"), dec("8.20"));
			case "sell-no-movement" -> verdict(Action.SELL, "Alphabet A", "GOOGL",
					dec("27"), dec("101.86"), dec("89.53"), dec("332.91"), dec("11.0"));
			default -> verdict(Action.SELL, "Alphabet A", "GOOGL",
					dec("27"), dec("101.86"), dec("89.53"), dec("332.91"), dec("13.77"));
		};
	}

	private static WatchBandService.Move moveFor(String name) {
		return switch (name) {
			case "watch-down" -> new WatchBandService.Move("US67066G1040", "NVIDIA", "NVDA",
					dec("113.40"), dec("120.00"), dec("-5.5"), dec("5.0"), "USD");
			case "watch-euro" -> new WatchBandService.Move("US67066G1040", "Rheinmetall", "RNMBY",
					dec("126.40"), dec("120.00"), dec("5.33"), dec("5.0"), "EUR");
			case "watch-no-ticker" -> new WatchBandService.Move("US67066G1040", "NVIDIA", null,
					dec("126.40"), dec("120.00"), dec("5.33"), dec("5.0"), "USD");
			default -> new WatchBandService.Move("US67066G1040", "NVIDIA", "NVDA",
					dec("126.40"), dec("120.00"), dec("5.33"), dec("5.0"), "USD");
		};
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("verdicts")
	@DisplayName("the holding banner matches the retiring implementation")
	void verdictBannerMatches(Case scenario) {
		JsonNode previous = scenario.entry().get("previous_pct");
		LocalAlertTextService.Banner banner = LocalAlertTextService.forVerdict(verdictFor(scenario.name()), "EUR",
				Objects.isNull(previous) || previous.isNull() ? null : dec(previous.asString()));

		assertThat(banner.title()).as("title for %s", scenario.name())
				.isEqualTo(scenario.entry().get("title").asString());
		assertThat(banner.body()).as("body for %s", scenario.name())
				.isEqualTo(scenario.entry().get("body").asString());
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("moves")
	@DisplayName("the watchlist banner matches the retiring implementation")
	void moveBannerMatches(Case scenario) {
		LocalAlertTextService.Banner banner = LocalAlertTextService.forMove(moveFor(scenario.name()), "EUR");

		assertThat(banner.title()).as("title for %s", scenario.name())
				.isEqualTo(scenario.entry().get("title").asString());
		assertThat(banner.body()).as("body for %s", scenario.name())
				.isEqualTo(scenario.entry().get("body").asString());
	}

	@Test
	@DisplayName("a first alert claims no movement it cannot substantiate")
	void firstAlertHasNoMovePhrase() {
		assertThat(LocalAlertTextService.movePhrase(dec("13.77"), null)).isEmpty();
		assertThat(LocalAlertTextService.movePhrase(null, dec("11.0"))).isEmpty();
		assertThat(LocalAlertTextService.movePhrase(dec("11.0"), dec("11.0"))).isEmpty();
	}

	@Test
	@DisplayName("the baseline covers both surfaces, so a passing run means something")
	void baselineIsNotEmpty() throws Exception {
		assertThat(verdicts()).hasSizeGreaterThan(5);
		assertThat(moves()).hasSizeGreaterThan(2);
	}

	private static BigDecimal dec(String value) {
		return new BigDecimal(value);
	}

	private static Verdict verdict(Action action, String name, String ticker, BigDecimal quantity,
			BigDecimal price, BigDecimal averageCost, BigDecimal pnlAbsolute,
			BigDecimal pnlPercent) {
		return new Verdict("US02079K3059", name, ticker, action, false, quantity, price,
				averageCost, null, pnlAbsolute, pnlPercent, dec("7.0"), dec("-10.0"), null, null,
				null, null, null);
	}

	@Test
	@DisplayName("a rounding tie goes half-up, the same way the Telegram card rounds it")
	void tieRoundsHalfUpLikeTheCard() {
		// Not in the frozen baselines (none carries a tie), pinned here because the banner used
		// HALF_EVEN while AlertTextService used HALF_UP — so the desktop banner and the Telegram card
		// could disagree on the same reading (+12.55 → +12.5 vs +12.6).
		//
		// The declared divergence from Python is "ties go half-up"; both channels have to mean it.
		LocalAlertTextService.Banner banner = LocalAlertTextService.forVerdict(
				verdict(Action.SELL, "Alphabet A", "GOOGL", dec("27"), dec("101.86"),
						dec("89.53"), dec("332.91"), dec("12.55")),
				"EUR", null);

		assertThat(banner.title() + " " + banner.body()).contains("+12.6");
	}
}
