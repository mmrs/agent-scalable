package capital.scalable.agent.chat.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A chat reply is formatted exactly as it is today, character for character.
 *
 * <p>The baselines come from the retiring implementation's own formatter
 * ({@code tests/baselines/chat/format.json}, written by {@code tests/freeze_chat_format.py}), so
 * this is not two implementations agreeing with my reading of the rules — it is the port agreeing
 * with what the user's phone actually renders.
 *
 * <p>Worth stating because it is not obvious from either source: some of the frozen outputs are
 * outcomes nobody would design. A blockquote survives {@code toHtml} untouched, because the quote
 * rule runs after escaping and by then the {@code >} is {@code &gt;}. A link whose URL contains a
 * space is not a link. These are frozen deliberately. Fixing them is a change to what the user
 * sees, which is a separate decision from porting, and a port that "improves" them silently makes
 * the two systems disagree during the overlap.
 */
class TelegramMarkupParityTest {

	private static final Path BASELINE = Path.of("tests", "baselines", "chat", "format.json");

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private record Case(String name, String input, Map<String, String> expected) {
		@Override
		public String toString() {
			return this.name;
		}
	}

	private static JsonNode root() throws Exception {
		return MAPPER.readTree(Files.readString(BASELINE));
	}

	static List<Case> cases() throws Exception {
		JsonNode cases = root().get("cases");
		List<Case> parsed = new ArrayList<>();
		cases.propertyNames().forEach(name -> {
			JsonNode entry = cases.get(name);
			parsed.add(new Case(name, entry.get("input").asString(), Map.of(
					"html", entry.get("html").asString(),
					"plain", entry.get("plain").asString(),
					"stripped", entry.get("stripped").asString(),
					"htmlToPlain", entry.get("html_to_plain").asString())));
		});
		return parsed;
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("cases")
	@DisplayName("toHtml matches the retiring formatter")
	void htmlMatches(Case scenario) {
		assertThat(TelegramMarkup.toHtml(scenario.input()))
				.as("HTML for %s", scenario.name())
				.isEqualTo(scenario.expected().get("html"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("cases")
	@DisplayName("toPlainText matches the retiring formatter")
	void plainMatches(Case scenario) {
		assertThat(TelegramMarkup.toPlainText(scenario.input()))
				.as("plain text for %s", scenario.name())
				.isEqualTo(scenario.expected().get("plain"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("cases")
	@DisplayName("stripModeLine matches the retiring formatter")
	void strippedMatches(Case scenario) {
		assertThat(TelegramMarkup.stripModeLine(scenario.input()))
				.as("stripped badge for %s", scenario.name())
				.isEqualTo(scenario.expected().get("stripped"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("cases")
	@DisplayName("htmlToPlain matches the retiring formatter")
	void htmlToPlainMatches(Case scenario) {
		assertThat(TelegramMarkup.htmlToPlain(TelegramMarkup.toHtml(scenario.input())))
				.as("flattened HTML for %s", scenario.name())
				.isEqualTo(scenario.expected().get("htmlToPlain"));
	}

	@Test
	@DisplayName("model labels match the retiring formatter")
	void modelLabelsMatch() throws Exception {
		JsonNode labels = root().get("model_labels");
		labels.propertyNames().forEach(model ->
				assertThat(TelegramMarkup.modelLabel(model))
						.as("label for %s", model)
						.isEqualTo(labels.get(model).asString()));
		assertThat(labels.size()).as("the baseline must carry cases at all").isGreaterThan(4);
	}

	@Test
	@DisplayName("the header rule is the same width")
	void ruleMatches() throws Exception {
		assertThat(TelegramMarkup.RULE).isEqualTo(root().get("rule").asString());
	}

	@Test
	@DisplayName("the baseline covers every construct, so a passing run means something")
	void baselineIsNotEmpty() throws Exception {
		// Every parameterised test above would vacuously pass on an empty baseline file, and a
		// missing file is exactly what a wholesale Python retirement would produce.
		assertThat(cases()).hasSizeGreaterThan(30);
	}
}
