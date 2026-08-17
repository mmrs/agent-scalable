package capital.scalable.agent.engine;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.VerdictEngineService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The gate the engine port rests on (task 4.7): the Java engine must reach the same verdicts as
 * the Python one, over the baselines frozen in {@code tests/baselines/}.
 *
 * <p>Those files carry both halves — {@code holdings} are the inputs, {@code verdicts} the
 * expected outputs, and each verdict records the thresholds and mute state that applied to it.
 *
 * <p>So scenarios that vary by configuration (a muted holding, a per-instrument override) are
 * covered without this test knowing anything about how configuration is loaded.
 *
 * <p>Actions must match exactly. Numbers are compared within a tolerance because the two
 * implementations use different numeric representations on purpose (design D8) — a differing
 * verdict is a bug, a differing fifteenth decimal is the point of the change.
 */
class PythonParityTest {

	private static final Path BASELINES =
			Path.of("tests", "baselines").toAbsolutePath().normalize();

	/** Matches the Python harness in {@code tests/parity.py}. */
	private static final BigDecimal TOLERANCE = new BigDecimal("1e-9");

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final VerdictEngineService engine = new VerdictEngineService();

	static Stream<Path> baselines() throws IOException {
		assertThat(BASELINES).as("frozen baselines are missing — run tools/parity freeze")
				.isDirectory();
		try (Stream<Path> files = Files.list(BASELINES)) {
			List<Path> found = files.filter(path -> path.toString().endsWith(".json")).sorted().toList();
			assertThat(found).as("no baselines found in %s", BASELINES).isNotEmpty();
			return found.stream();
		}
	}

	private static BigDecimal decimal(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return (Objects.isNull(value) || value.isNull()) ? null : new BigDecimal(value.asText());
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		return (Objects.isNull(value) || value.isNull()) ? null : value.asText();
	}

	private static void assertClose(BigDecimal expected, BigDecimal actual, String what) {
		if (Objects.isNull(expected) || Objects.isNull(actual)) {
			assertThat(actual).as("%s: expected %s", what, expected).isEqualTo(expected);
			return;
		}
		BigDecimal scale = expected.abs().max(actual.abs()).max(BigDecimal.ONE);
		assertThat(expected.subtract(actual).abs())
				.as("%s: expected %s, got %s", what, expected, actual)
				.isLessThanOrEqualTo(TOLERANCE.multiply(scale));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("baselines")
	@DisplayName("the Java engine reproduces the Python verdicts")
	void reproducesPythonVerdicts(Path baseline) throws IOException {
		JsonNode document = MAPPER.readTree(Files.readString(baseline));
		String scenario = baseline.getFileName().toString();

		List<String> checked = new ArrayList<>();
		for (JsonNode expected : document.get("verdicts")) {
			String isin = expected.get("isin").asText();
			JsonNode source = holdingFor(document, isin);
			assertThat(source).as("%s: no holding backing verdict %s", scenario, isin).isNotNull();

			Verdict actual = this.engine.evaluate(
					new Holding(isin, text(source, "name"), text(source, "ticker"),
							decimal(source, "quantity"), decimal(source, "price"),
							decimal(source, "avg_cost"), text(source, "currency")),
					thresholdsFrom(expected),
					expected.get("muted").asBoolean(),
					text(expected, "note"));

			String where = scenario + " / " + isin;
			assertThat(actual.action().name())
					.as("%s: action", where).isEqualTo(expected.get("action").asText());
			assertThat(actual.actionable())
					.as("%s: actionable", where).isEqualTo(expected.get("actionable").asBoolean());
			assertThat(actual.muted())
					.as("%s: muted", where).isEqualTo(expected.get("muted").asBoolean());

			assertClose(decimal(expected, "pnl_pct"), actual.profitLossPercent(), where + ": pnl_pct");
			assertClose(decimal(expected, "pnl_abs"), actual.profitLossAbsolute(), where + ": pnl_abs");
			assertClose(decimal(expected, "value"), actual.value(), where + ": value");
			assertClose(decimal(expected, "sell_at"), actual.sellAt(), where + ": sell_at");
			assertClose(decimal(expected, "buy_at"), actual.buyAt(), where + ": buy_at");
			assertClose(decimal(expected, "distance_pct"), actual.distancePercent(),
					where + ": distance_pct");
			checked.add(isin);
		}

		// An empty scenario is legitimate, but a scenario that silently stopped covering its
		// holdings would pass this test while proving nothing.
		assertThat(checked).as("%s: verdicts checked", scenario)
				.hasSize(document.get("verdicts").size());
	}

	@Test
	@DisplayName("the baselines collectively exercise every action and both mute states")
	void baselinesAreRepresentative() throws IOException {
		List<String> actions = new ArrayList<>();
		boolean sawMuted = false;
		for (Path baseline : baselines().toList()) {
			for (JsonNode verdict : MAPPER.readTree(Files.readString(baseline)).get("verdicts")) {
				actions.add(verdict.get("action").asText());
				sawMuted |= verdict.get("muted").asBoolean();
			}
		}
		assertThat(actions).contains("SELL", "BUY", "HOLD");
		assertThat(sawMuted).as("no muted holding in any baseline").isTrue();
	}

	@Test
	@DisplayName("an unpriced holding never becomes a verdict — it becomes an issue")
	void unpricedHoldingsAreExcludedNotEvaluated() throws IOException {
		// The Python engine drops an unpriced holding from both `holdings` and `verdicts`,
		// reporting it in `issues` instead. Java's NOT_EVALUATED path is defensive only; the
		// contract the two implementations share is that no verdict is produced at all.
		//
		// Anything that assembles a document must filter before evaluating, not evaluate and emit
		// nulls.
		JsonNode unpriced = MAPPER.readTree(Files.readString(BASELINES.resolve("unpriced.json")));
		assertThat(unpriced.get("issues")).isNotEmpty();
		for (JsonNode verdict : unpriced.get("verdicts")) {
			assertThat(verdict.get("pnl_pct").isNull())
					.as("%s produced a verdict despite having no quote", verdict.get("isin").asText())
					.isFalse();
		}
	}

	private static JsonNode holdingFor(JsonNode document, String isin) {
		for (JsonNode holding : document.get("holdings")) {
			if (isin.equals(holding.get("isin").asText())) {
				return holding;
			}
		}
		return null;
	}

	private static VerdictProperties thresholdsFrom(JsonNode verdict) {
		// The baseline records the thresholds that actually applied to this holding, so a
		// per-instrument override is honoured without loading configuration here.
		//
		// min_abs is read, not nulled: leaving it out ran the port with no floor, silencing the
		// one threshold that can turn a SELL into a HOLD. The four re-alert thresholds stay null
		// because the verdict engine does not consult them.
		return new VerdictProperties(
				decimal(verdict, "sell_pct"), decimal(verdict, "buy_pct"),
				decimal(verdict, "min_abs"), null, null, null, null);
	}
}
