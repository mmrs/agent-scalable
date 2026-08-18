package capital.scalable.agent.engine.model;

import java.math.BigDecimal;

/**
 * A streak of same-direction alerts, and how far it has come.
 *
 * <p>Built from fires, not from readings: {@code length} counts consecutive alerts in
 * {@code direction}, and selects the rung of the re-alert ladder.
 *
 * <p>{@code origin} is the reading the streak started from; {@code extreme} the furthest reading
 * seen since, sub-gate readings included — what the retrace measures travel against.
 *
 * <p>No timestamp, deliberately: a run is ended by movement (reversal or retrace) or by losing
 * standing, never by elapsed time.
 */
public record Run(Direction direction, int length, BigDecimal origin, BigDecimal extreme) {

	/** Which way the streak points. Absence of a {@code Run} is the third state: no streak. */
	public enum Direction {
		UP,
		DOWN
	}

	/** {@code +1} for UP, {@code -1} for DOWN — lets travel arithmetic be written once. */
	public int sign() {
		return this.direction == Direction.UP ? 1 : -1;
	}

	public static Run started(Direction direction, BigDecimal origin, BigDecimal reading) {
		return new Run(direction, 1, origin, reading);
	}

	/** One more fire the same way; the extreme catches up with the reading if it is further. */
	public Run extended(BigDecimal reading) {
		return new Run(this.direction, this.length + 1, this.origin, furthest(reading));
	}

	/** The extreme advanced to {@code reading} when it is further in this run's direction. */
	public Run observed(BigDecimal reading) {
		BigDecimal furthest = furthest(reading);
		return furthest.compareTo(this.extreme) == 0 ? this : new Run(this.direction, this.length,
				this.origin, furthest);
	}

	private BigDecimal furthest(BigDecimal reading) {
		return reading.subtract(this.extreme).signum() * sign() > 0 ? reading : this.extreme;
	}
}
