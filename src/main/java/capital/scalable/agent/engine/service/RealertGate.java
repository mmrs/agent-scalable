package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Verdict;

import org.springframework.stereotype.Service;

/**
 * Decides which actionable verdicts are actually said out loud, and remembers them.
 *
 * <p>A pure movement gate with no clock: having alerted at reading V, the instrument stays quiet
 * until the reading has moved far enough from V. The threshold differs by direction, so a SELL can
 * re-alert on a small further climb while staying quiet through a larger wobble down — the two are
 * not equally interesting, and a single threshold could not express that.
 *
 * <p>Measurement is from the last alert fired, not from a fixed baseline. A position drifting
 * steadily upward therefore re-alerts at intervals rather than once, and one oscillating around
 * its last alert stays silent.
 */
@Service
public class RealertGate {

	/**
	 * @param emitted verdicts to raise now, each carrying the reading it was last raised at
	 */
	public record Outcome(List<Verdict> emitted, AlertState state) {
	}

	/**
	 * @param seed when true, record every current verdict without emitting any — a first run must
	 *     not open with a wall of alerts for positions the user already knows about
	 */
	public Outcome apply(List<Verdict> verdicts, AlertState state, VerdictProperties thresholds,
			Boolean seed) {
		boolean seeding = (seed == null) ? state.isFresh() : seed;
		List<Verdict> emitted = new ArrayList<>();

		for (Verdict verdict : verdicts) {
			// An unpriced holding has no reading to compare, and a muted one is never raised.
			if (!verdict.actionable() || verdict.profitLossPercent() == null) {
				continue;
			}
			AlertKey key = AlertKey.of(verdict);
			BigDecimal reading = verdict.profitLossPercent();

			if (seeding) {
				state.record(key, reading);
				continue;
			}

			BigDecimal previous = state.last(key).orElse(null);
			if (previous == null) {
				state.record(key, reading);
				emitted.add(verdict);
				continue;
			}

			BigDecimal move = reading.subtract(previous);
			if (move.abs().compareTo(gateFor(verdict, move, thresholds)) >= 0) {
				state.record(key, reading);
				emitted.add(verdict);
			}
		}

		state.markSeeded();
		return new Outcome(List.copyOf(emitted), state);
	}

	private static BigDecimal gateFor(Verdict verdict, BigDecimal move, VerdictProperties thresholds) {
		boolean up = move.compareTo(BigDecimal.ZERO) >= 0;
		if (verdict.action() == Action.BUY) {
			return up ? thresholds.buyRealertUpPct() : thresholds.buyRealertDownPct();
		}
		return up ? thresholds.sellRealertUpPct() : thresholds.sellRealertDownPct();
	}
}
