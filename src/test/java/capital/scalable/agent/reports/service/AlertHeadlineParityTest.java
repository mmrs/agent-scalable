package capital.scalable.agent.reports.service;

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

import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The journal line reads exactly as the previous system writes it.
 *
 * <p>Baselines are frozen from `signals._headline` itself by `tests/freeze_headlines.py`, so this
 * compares against the sentence the user has been reading for months rather than against my
 * description of it.
 *
 * <p>Every case is a branch of that function: a gain, a loss, the singular "1 share", and a holding
 * with no cost basis, which must say so rather than print a percentage it cannot compute.
 */
class AlertHeadlineParityTest {

	private static final Path BASELINE =
			Path.of("tests", "baselines", "alerts", "headlines.json");

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private record Case(String name, JsonNode in, String expected) {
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
					root.get(name).get("headline").asString()));
		}
		assertThat(cases).as("an empty baseline would prove nothing").isNotEmpty();
		return cases;
	}

	private static BigDecimal num(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return Objects.isNull(value) || value.isNull() ? null : new BigDecimal(value.asString());
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("cases")
	@DisplayName("matches the line the previous system writes")
	void matchesFrozenHeadline(Case testCase) {
		JsonNode in = testCase.in();
		Verdict verdict = new Verdict("ISIN", "Name", "TICK",
				Action.valueOf(in.get("action").asString()), false,
				num(in, "quantity"), num(in, "price"), num(in, "avg_cost"), null,
				num(in, "pnl_abs"), num(in, "pnl_pct"),
				num(in, "sell_pct"), num(in, "buy_pct"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);

		assertThat(AlertHeadlineService.of(verdict, "EUR")).isEqualTo(testCase.expected());
	}
}
