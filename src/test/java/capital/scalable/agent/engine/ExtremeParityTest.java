package capital.scalable.agent.engine;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.engine.service.ExtremeTrackerService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * High and low records are set on the same prices in both systems.
 *
 * <p>Frozen as insurance rather than because a divergence was suspected.
 *
 * <p>Python guards the comparison with a 1e-9 epsilon and the port compares BigDecimal strictly, but
 * the epsilon is strict here rather than generous — it makes a record harder to set, not easier —
 * and broker quotes never differ by less than it, so the two cannot disagree on any real price.
 *
 * <p>The silent cases are the ones worth freezing. A first sighting is not a record, and equalling
 * a record is not beating it; both are easy to get wrong in a way that marks every instrument as an
 * all-time high on day one.
 *
 * <p>Regenerate with {@code python3 tests/parity.py --freeze}.
 */
class ExtremeParityTest {

	private static final Path BASELINE = Path.of("tests", "baselines", "extremes",
			"records.json").toAbsolutePath().normalize();

	private static final String ISIN = "NL0010273215";

	private static final Instant NOW = Instant.parse("2026-08-10T10:00:00Z");

	@Test
	@DisplayName("every frozen record decision is reproduced")
	void extremesMatchThePythonBaseline() throws IOException {
		assertThat(BASELINE).isRegularFile();
		JsonNode cases = new ObjectMapper().readTree(Files.readString(BASELINE)).get("cases");
		assertThat(cases.size()).isPositive();

		cases.propertyNames().forEach(name -> {
			JsonNode expected = cases.get(name);
			ExtremeTrackerService tracker = new ExtremeTrackerService();

			Map<String, ExtremeTrackerService.Extreme> known = Map.of();
			if (!expected.get("seen").isNull()) {
				// One prior observation establishes both the high and the low.
				known = tracker.update(known,
						Map.of(ISIN, new BigDecimal(expected.get("seen").asString())),
						NOW, false).extremes();
			}

			ExtremeTrackerService.Outcome outcome = tracker.update(known,
					Map.of(ISIN, new BigDecimal(expected.get("price").asString())), NOW, false);
			ExtremeTrackerService.Flags flags =
					outcome.flags().getOrDefault(ISIN, new ExtremeTrackerService.Flags(false, false));

			assertThat(flags.newHigh()).as("%s: new high", name)
					.isEqualTo(expected.get("new_high").asBoolean());
			assertThat(flags.newLow()).as("%s: new low", name)
					.isEqualTo(expected.get("new_low").asBoolean());
		});
	}

	@Test
	@DisplayName("a first sighting and an equalled record both stay silent")
	void theSilentCasesArePresent() throws IOException {
		// Guards the guard: without these two the baseline would pass on an implementation that
		// called every price a record.
		JsonNode cases = new ObjectMapper().readTree(Files.readString(BASELINE)).get("cases");

		assertThat(cases.get("first-sighting").get("new_high").asBoolean()).isFalse();
		assertThat(cases.get("equals-the-high").get("new_high").asBoolean()).isFalse();
	}
}
