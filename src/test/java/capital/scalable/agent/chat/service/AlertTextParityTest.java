package capital.scalable.agent.chat.service;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Alerts read exactly as they do today, character for character.
 *
 * <p>The baselines are frozen from the retiring implementation's own formatter
 * (`tests/baselines/alerts/telegram_text.json`, written by `tests/freeze_alert_text.py`).
 *
 * <p>So this is not two implementations agreeing on my description of the format — it is the port
 * agreeing with the thing the user actually receives on their phone several times a day.
 *
 * <p>Every case exercises a branch that was easy to get wrong: a first alert with no prior reading,
 * an alert with one, a watchlist move whose "previous" is a price rather than a percentage.
 *
 * <p>Also a non-euro currency, a name long enough to be truncated, a holding with no ticker and no
 * price, and the running-high and running-low decorations.
 */
class AlertTextParityTest {

	private static final Path BASELINE =
			Path.of("tests", "baselines", "alerts", "telegram_text.json");

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private record Case(String name, JsonNode inputs, String expected) {
		@Override
		public String toString() {
			return this.name;
		}
	}

	static List<Case> cases() throws Exception {
		JsonNode root = MAPPER.readTree(Files.readString(BASELINE));
		List<Case> cases = new ArrayList<>();
		for (String name : root.propertyNames()) {
			cases.add(new Case(name, root.get(name).get("inputs"),
					root.get(name).get("telegram_text").asString()));
		}
		assertThat(cases).as("the baseline must not be empty, or this test proves nothing")
				.isNotEmpty();
		return cases;
	}

	private static BigDecimal number(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return Objects.isNull(value) || value.isNull() ? null : new BigDecimal(value.asString());
	}

	private static String string(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return Objects.isNull(value) || value.isNull() ? null : value.asString();
	}

	private static boolean flag(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return Objects.nonNull(value) && !value.isNull() && value.asBoolean();
	}

	private static String emojiFor(String kind) {
		return switch (kind) {
			case "buy" -> "🩸";
			case "watch" -> "👀";
			default -> "💰";
		};
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("cases")
	@DisplayName("matches the message the previous system sends")
	void matchesFrozenText(Case testCase) {
		JsonNode in = testCase.inputs();

		String actual = new AlertTextService().composeForParity(
				emojiFor(string(in, "kind")), string(in, "action"), string(in, "name"),
				string(in, "ticker"), number(in, "price"), string(in, "currency"),
				number(in, "value"), number(in, "prev"), number(in, "prev_price"),
				number(in, "threshold"), flag(in, "is_ath"), flag(in, "is_atl"));

		assertThat(actual).isEqualTo(testCase.expected());
	}
}
