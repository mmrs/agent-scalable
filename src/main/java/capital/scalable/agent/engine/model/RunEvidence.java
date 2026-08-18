package capital.scalable.agent.engine.model;

import java.math.BigDecimal;

/**
 * What a laddered alert fired under: its place in the streak, and the gate it cleared.
 *
 * <p>Carried beside the verdict so every surface — banner, chat, journal — states the same
 * evidence. The phrasing is repetition, not conviction: a third consecutive rise is a fact about
 * the alert history, never a claim about what happens next.
 *
 * @param count consecutive same-direction fires, this one included
 * @param rung the ladder entry that was in force, 0-based
 */
public record RunEvidence(Run.Direction direction, int count, int rung, BigDecimal gate) {

	/** "3rd consecutive rise (gate 0.5)" — the one phrase every channel uses. */
	public String label() {
		return ordinal(this.count) + " consecutive "
				+ (this.direction == Run.Direction.UP ? "rise" : "fall")
				+ " (gate " + this.gate.stripTrailingZeros().toPlainString() + ")";
	}

	private static String ordinal(int value) {
		if (value % 100 >= 11 && value % 100 <= 13) {
			return value + "th";
		}
		return value + switch (value % 10) {
			case 1 -> "st";
			case 2 -> "nd";
			case 3 -> "rd";
			default -> "th";
		};
	}
}
