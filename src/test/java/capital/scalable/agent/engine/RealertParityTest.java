package capital.scalable.agent.engine;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.engine.service.RealertLadderService;
import capital.scalable.agent.TestGates;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.RealertGateService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The re-alert gate speaks in both systems on the same readings.
 *
 * <p>This was outside parity entirely. The verdict scenarios call `evaluate` directly, so
 * `prev_pct` is null in every frozen case and the gate never runs — four configured thresholds and
 * the whole question of alert spam versus silence, compared nowhere.
 *
 * <p>It is the same gap that hid the minimum-gain floor, one subsystem larger.
 *
 * <p>The frozen readings sit on each threshold as well as either side, because the gate compares a
 * <em>difference</em> of two percentages.
 *
 * <p>A difference lands off-exact more readily than a single ratio: 10.7 minus 10.0 is
 * 0.7000000000000011 in IEEE-754 and exactly 0.7 in decimal, so the two implementations reach the
 * same verdict by visibly different arithmetic.
 *
 * <p>Regenerate with {@code python3 tests/parity.py --freeze}.
 */
class RealertParityTest {

	private static final Path BASELINE =
			Path.of("tests", "baselines", "realert", "gate.json").toAbsolutePath().normalize();

	/** The shipped re-alert thresholds; the gate reads only these four. */
	private static final VerdictProperties THRESHOLDS = new VerdictProperties(
			new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
			TestGates.realert("0.7", "0.5", "1.5", "3.0"));

	private static Verdict probe(String action, BigDecimal profitPercent) {
		return new Verdict("NL0010273215", "probe", null, Action.valueOf(action), false,
				BigDecimal.ONE, new BigDecimal("100"), new BigDecimal("100"), new BigDecimal("100"),
				new BigDecimal("1000"), profitPercent,
				new BigDecimal("7.0"), new BigDecimal("-10.0"),
				null, null, null, Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	@Test
	@DisplayName("every frozen re-alert decision is reproduced")
	void gateMatchesThePythonBaseline() throws IOException {
		assertThat(BASELINE)
				.as("frozen re-alert baseline is missing — run: python3 tests/parity.py --freeze")
				.isRegularFile();

		JsonNode cases = new ObjectMapper().readTree(Files.readString(BASELINE)).get("cases");
		assertThat(cases.size()).as("a baseline with no cases would pass vacuously").isPositive();

		cases.propertyNames().forEach(name -> {
			JsonNode expected = cases.get(name);
			Verdict verdict = probe(expected.get("action").asString(),
					new BigDecimal(expected.get("current").asString()));

			AlertState state = AlertState.of(Map.of(
					AlertKey.of(verdict), new BigDecimal(expected.get("previous").asString())));
			RealertGateService.Outcome outcome =
					new RealertGateService(new RealertLadderService()).apply(List.of(verdict), state, THRESHOLDS, false);

			assertThat(!outcome.emitted().isEmpty())
					.as("%s: %s -> %s", name, expected.get("previous").asString(),
							expected.get("current").asString())
					.isEqualTo(expected.get("emitted").asBoolean());
		});
	}

	@Test
	@DisplayName("the baseline covers both directions of both actions")
	void baselineCoversEveryThreshold() throws IOException {
		// Four thresholds; a baseline exercising three would look complete and constrain nothing
		// about the fourth.
		String names = Files.readString(BASELINE);
		assertThat(names).contains("sell-up-", "sell-down-", "buy-up-", "buy-down-");
	}
}
