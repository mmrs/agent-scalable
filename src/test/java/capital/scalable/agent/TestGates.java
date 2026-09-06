package capital.scalable.agent;

import java.math.BigDecimal;
import java.util.List;

import capital.scalable.agent.config.LadderProperties;
import capital.scalable.agent.config.VerdictProperties;

/**
 * One-rung re-alert gates for tests: the ladder shape carrying a single scalar per direction, so
 * a test that cares about one threshold rather than a ladder keeps its numbers and its meaning.
 */
public final class TestGates {

	/** Inert while ladders have one rung; any positive value will do. */
	public static final BigDecimal RETRACE = new BigDecimal("40");

	private TestGates() {
	}

	public static VerdictProperties.RealertProperties realert(String sellUp, String sellDown,
			String buyUp, String buyDown) {
		return new VerdictProperties.RealertProperties(
				new LadderProperties(rung(sellUp), rung(sellDown)),
				new LadderProperties(rung(buyUp), rung(buyDown)), RETRACE);
	}

	private static List<BigDecimal> rung(String value) {
		return List.of(new BigDecimal(value));
	}
}
