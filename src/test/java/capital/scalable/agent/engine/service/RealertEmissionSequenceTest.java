package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.TestGates;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Verdict;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Frozen emission sequences, written against the pre-ladder gate (design D7).
 *
 * <p>Each test scripts a reading sequence and pins the exact fire pattern as a literal —
 * {@code F} fired, {@code .} silent. The ladder refactor must reproduce every pattern here
 * under one-rung ladders, or its no-op claim is false.
 *
 * <p>Do not regenerate these from the code under test; that is the one way this file can
 * stop proving anything.
 */
class RealertEmissionSequenceTest {

	private static final VerdictProperties THRESHOLDS = new VerdictProperties(
			new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
			TestGates.realert("0.7", "0.5", "1.5", "3.0"));

	private final RealertGateService gate = new RealertGateService(new RealertLadderService());

	private static Verdict verdict(Action action, String profitPercent) {
		return new Verdict("US0378331005", "Test Co", "TST", action, false,
				new BigDecimal("10"), new BigDecimal("110"), new BigDecimal("100"),
				new BigDecimal("1100"), new BigDecimal("100"),
				profitPercent == null ? null : new BigDecimal(profitPercent),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	/** Runs the readings through a shared state and returns the fire pattern. */
	private String pattern(Action action, AlertState state, String... readings) {
		StringBuilder fired = new StringBuilder();
		for (String reading : readings) {
			List<Verdict> emitted = this.gate
					.apply(List.of(verdict(action, reading)), state, THRESHOLDS, null)
					.emitted();
			fired.append(emitted.isEmpty() ? '.' : 'F');
		}
		return fired.toString();
	}

	private static AlertState sellAt(String reading) {
		Map<AlertKey, BigDecimal> readings = new HashMap<>();
		readings.put(new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal(reading));
		return AlertState.of(readings);
	}

	@Test
	@DisplayName("a steady climb fires on every step that clears the up gate")
	void steadyClimb() {
		assertThat(pattern(Action.SELL, sellAt("12.0"),
				"12.8", "13.6", "14.4", "15.2", "15.5", "16.0"))
				.as("four 0.8 steps fire, +0.3 silent, then 0.8 from the last fire fires")
				.isEqualTo("FFFF.F");
	}

	@Test
	@DisplayName("oscillation inside both gates never fires")
	void oscillation() {
		assertThat(pattern(Action.SELL, sellAt("12.0"),
				"12.3", "11.8", "12.4", "11.9", "12.0"))
				.isEqualTo(".....");
	}

	@Test
	@DisplayName("the boundary: exactly at the gate fires, a zero move does not")
	void boundaries() {
		assertThat(pattern(Action.SELL, sellAt("12.0"),
				"12.0", "12.69", "12.7", "12.7", "12.2"))
				.as("zero move silent, just-under silent, exact fires, zero again, -0.5 fires")
				.isEqualTo("..F.F");
	}

	@Test
	@DisplayName("direction picks the gate: down fires at 0.5 where up needs 0.7")
	void asymmetry() {
		assertThat(pattern(Action.SELL, sellAt("12.0"),
				"11.5", "11.0", "11.6", "10.4"))
				.as("-0.5 fires, -0.5 fires, +0.6 silent, then -1.2 from 11.0 fires")
				.isEqualTo("FF.F");
	}

	@Test
	@DisplayName("a buy dip deepening and recovering uses the buy gates")
	void buyGates() {
		Map<AlertKey, BigDecimal> readings = new HashMap<>();
		readings.put(new AlertKey("US0378331005", AlertKey.Kind.BUY), new BigDecimal("-12.0"));
		assertThat(pattern(Action.BUY, AlertState.of(readings),
				"-14.0", "-15.0", "-13.5", "-10.4"))
				.as("-2.0 silent, -3.0 fires, +1.5 fires, +3.1 fires")
				.isEqualTo(".FFF");
	}

	@Test
	@DisplayName("a fresh state seeds the first sighting silently, then gates normally")
	void seedingThenGating() {
		assertThat(pattern(Action.SELL, AlertState.empty(),
				"12.0", "12.5", "12.8", "13.0"))
				.as("seed, +0.5 silent, +0.8 fires, +0.2 silent")
				.isEqualTo("..F.");
	}

	@Test
	@DisplayName("a never-seen instrument on an established state fires immediately")
	void firstSightingEstablished() {
		Map<AlertKey, BigDecimal> readings = new HashMap<>();
		readings.put(new AlertKey("OTHER", AlertKey.Kind.SELL), new BigDecimal("5"));
		assertThat(pattern(Action.SELL, AlertState.of(readings),
				"12.0", "12.5", "12.8"))
				.as("first sighting fires and records, +0.5 silent, +0.8 fires")
				.isEqualTo("F.F");
	}
}
