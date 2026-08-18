package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

import capital.scalable.agent.engine.model.Run;

import org.springframework.stereotype.Service;

/**
 * The one place a re-alert gate is chosen and a run advanced.
 *
 * <p>Both gate paths — verdict re-alerts and watch bands — delegate here, so up and down are the
 * same arithmetic with the sign flipped rather than two branches that can drift apart (design D4).
 *
 * <p>The rung is the count of consecutive same-direction fires; a ladder's last entry repeats
 * forever, so the ladder's own length is the cap.
 *
 * <p>Pure and clockless: identical reading sequences produce identical decisions whatever their
 * spacing. The only inputs are the run, the two readings, and configuration.
 */
@Service
public class RealertLadderService {

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	/** The two ladders a key is gated by, and the retrace fraction that ends its runs. */
	public record Ladders(List<BigDecimal> up, List<BigDecimal> down, BigDecimal retracePct) {
	}

	/**
	 * @param fire whether the move cleared the gate in force
	 * @param run the run after this evaluation — null when there is none
	 * @param gate the gate that was tested, for the alert's evidence; null when no move was judged
	 * @param rung which ladder entry {@code gate} was, 0-based; -1 when no move was judged
	 */
	public record Decision(boolean fire, Run run, BigDecimal gate, int rung) {
	}

	/**
	 * Judge one reading against the ladder, and advance or end the run.
	 *
	 * @param run the current run, or null for none
	 * @param previous the reading the instrument last alerted at
	 * @param reading the current reading
	 */
	public Decision decide(Run run, BigDecimal previous, BigDecimal reading, Ladders ladders) {
		// The extreme advances on every evaluation, fired or not — then the retrace is judged
		// against it, so travel handed back through sub-gate readings still counts (design D2).
		Run current = Objects.isNull(run) ? null : run.observed(reading);
		if (Objects.nonNull(current) && retraced(current, reading, ladders.retracePct())) {
			current = null;
		}

		BigDecimal move = reading.subtract(previous);
		if (move.signum() == 0) {
			// A zero move never fires and never advances — a dead-flat name builds no streak.
			return new Decision(false, current, null, -1);
		}

		Run.Direction direction = move.signum() > 0 ? Run.Direction.UP : Run.Direction.DOWN;
		List<BigDecimal> ladder = direction == Run.Direction.UP ? ladders.up() : ladders.down();
		int rung = rungFor(current, direction, ladder);
		BigDecimal gate = ladder.get(rung);

		if (move.abs().compareTo(gate) < 0) {
			return new Decision(false, current, gate, rung);
		}
		Run advanced = (Objects.nonNull(current) && current.direction() == direction)
				? current.extended(reading)
				: Run.started(direction, previous, reading);
		return new Decision(true, advanced, gate, rung);
	}

	/**
	 * The gate a continuation of {@code run} in its own direction faces next.
	 *
	 * <p>For status views answering "why is this name so loud". This is the streak's next bar,
	 * never the gate an alert already fired under — fired gates are recorded as evidence by the
	 * gate paths at the moment they fire.
	 */
	public BigDecimal continuationGate(Run run, Ladders ladders) {
		List<BigDecimal> ladder = run.direction() == Run.Direction.UP
				? ladders.up() : ladders.down();
		return ladder.get(rungFor(run, run.direction(), ladder));
	}

	/** The one rung formula: the run's length capped at the ladder's end, or the first rung. */
	private static int rungFor(Run run, Run.Direction direction, List<BigDecimal> ladder) {
		return (Objects.nonNull(run) && run.direction() == direction)
				? Math.min(run.length(), ladder.size() - 1) : 0;
	}

	/** Whether the reading has given back at least the retrace fraction of the run's travel. */
	private static boolean retraced(Run run, BigDecimal reading, BigDecimal retracePct) {
		BigDecimal travel = run.extreme().subtract(run.origin())
				.multiply(BigDecimal.valueOf(run.sign()));
		if (travel.signum() <= 0) {
			return false;   // no travel yet, nothing to give back
		}
		BigDecimal givenBack = run.extreme().subtract(reading)
				.multiply(BigDecimal.valueOf(run.sign()));
		return givenBack.multiply(HUNDRED).compareTo(travel.multiply(retracePct)) >= 0;
	}
}
