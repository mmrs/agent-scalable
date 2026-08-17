package capital.scalable.agent.engine;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.StatePrunerService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pruning drops the same keys in both systems.
 *
 * <p>This matters more than it looks. D10 rules out a TTL on alert state, so pruning is the only
 * thing that ever removes a key.
 *
 * <p>A divergence here is unbounded growth in one system or premature forgetting in the other, and
 * premature forgetting re-alerts on a position the user already acknowledged.
 *
 * <p>Both systems refuse to prune from an empty subject list, on the reasoning that a
 * successful-but-empty broker response is more likely a blip than a liquidation.
 *
 * <p>Both also guard the two lists <em>independently</em>, the part worth freezing: a single
 * combined guard behaves identically until exactly one list comes back empty, and
 * {@code empty-holdings-still-prunes-watch} is the only case that separates them.
 *
 * <p>Regenerate with {@code python3 tests/parity.py --freeze}.
 */
class PruneParityTest {

	private static final Path BASELINE =
			Path.of("tests", "baselines", "prune", "cases.json").toAbsolutePath().normalize();

	private static Holding holding(String isin) {
		return new Holding(isin, isin, null, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, "EUR");
	}

	private static WatchItem watchItem(String isin) {
		return new WatchItem(isin, isin, null, BigDecimal.ONE, "EUR", false);
	}

	private static <T> List<T> mapNode(JsonNode array, Function<String, T> make) {
		List<T> values = new ArrayList<>();
		array.forEach(node -> values.add(make.apply(node.asString())));
		return values;
	}

	@Test
	@DisplayName("every frozen prune outcome is reproduced")
	void pruneMatchesThePythonBaseline() throws IOException {
		assertThat(BASELINE)
				.as("frozen prune baseline is missing — run: python3 tests/parity.py --freeze")
				.isRegularFile();

		JsonNode cases = new ObjectMapper().readTree(Files.readString(BASELINE)).get("cases");
		assertThat(cases.size()).as("a baseline with no cases would pass vacuously").isPositive();

		cases.propertyNames().forEach(name -> {
			JsonNode expected = cases.get(name);

			Map<AlertKey, BigDecimal> readings = new LinkedHashMap<>();
			expected.get("before").forEach(key -> readings.put(parse(key.asString()), BigDecimal.ONE));
			AlertState state = AlertState.of(readings);

			StatePrunerService.Result result = new StatePrunerService().prune(state,
					mapNode(expected.get("holdings"), PruneParityTest::holding),
					mapNode(expected.get("watchlist"), PruneParityTest::watchItem));

			assertThat(result.total())
					.as("%s: dropped count", name)
					.isEqualTo(expected.get("dropped").asInt());

			List<AlertKey> remaining = new ArrayList<>();
			expected.get("remaining").forEach(key -> remaining.add(parse(key.asString())));
			assertThat(state.readings().keySet())
					.as("%s: surviving keys", name)
					.containsExactlyInAnyOrderElementsOf(remaining);
		});
	}

	/** The baseline predates {@link AlertKey} and freezes keys as {@code isin|KIND} strings. */
	private static AlertKey parse(String frozen) {
		int separator = frozen.lastIndexOf('|');
		return new AlertKey(frozen.substring(0, separator),
				AlertKey.Kind.valueOf(frozen.substring(separator + 1)));
	}

	@Test
	@DisplayName("the baseline separates the two guards")
	void baselinePinsGuardIndependence() throws IOException {
		// Without this case a combined guard would pass every other one.
		JsonNode cases = new ObjectMapper().readTree(Files.readString(BASELINE)).get("cases");

		assertThat(cases.get("empty-holdings-still-prunes-watch").get("dropped").asInt())
				.as("an empty holdings list must not stop watch anchors being pruned")
				.isEqualTo(1);
	}
}
