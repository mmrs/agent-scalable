package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import capital.scalable.agent.config.LadderProperties;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.RunEvidence;
import capital.scalable.agent.engine.model.Verdict;

import org.springframework.stereotype.Service;

/**
 * Decides which actionable verdicts are actually said out loud, and remembers them.
 *
 * <p>A pure movement gate with no clock: having alerted at reading V, the instrument stays quiet
 * until the reading has moved far enough from V.
 *
 * <p>The gate itself comes from the run-aware ladder — consecutive same-direction alerts face
 * progressively tighter gates, and the streak ends on reversal, retrace, or losing standing
 * ({@link RealertLadderService}).
 *
 * <p>Measurement is from the last alert fired, not from a fixed baseline. A position drifting
 * steadily upward therefore re-alerts at intervals rather than once, and one oscillating around
 * its last alert stays silent.
 */
@Service
public class RealertGateService {

	private final RealertLadderService ladder;

	public RealertGateService(RealertLadderService ladder) {
		this.ladder = ladder;
	}

	/**
	 * @param emitted verdicts to raise now, each carrying the reading it was last raised at
	 * @param evidence per ISIN, the streak a laddered fire happened under — absent for an entry
	 *     alert, where no gate was judged
	 */
	public record Outcome(List<Verdict> emitted, AlertState state,
			Map<String, RunEvidence> evidence) {
	}

	/**
	 * @param seed when true, record every current verdict without emitting any — a first run must
	 *     not open with a wall of alerts for positions the user already knows about
	 */
	public Outcome apply(List<Verdict> verdicts, AlertState state, VerdictProperties thresholds,
			Boolean seed) {
		boolean seeding = (Objects.isNull(seed)) ? state.isFresh() : seed;
		List<Verdict> emitted = new ArrayList<>();
		Map<String, RunEvidence> evidence = new LinkedHashMap<>();

		for (Verdict verdict : verdicts) {
			// A quote blip: nothing was measured and nothing was decided, so the streak
			// survives it. Checked before standing — an unpriced holding is always HOLD, and
			// letting it fall through would wipe the run every time a quote goes missing.
			if (!verdict.evaluated()) {
				continue;
			}
			// Losing standing ends the streak (design D3): a HOLD or a mute clears the runs while
			// the readings stay, so a later re-entry is gated by the first rung, not the floor.
			if (!verdict.actionable()) {
				state.recordRun(new AlertKey(verdict.isin(), AlertKey.Kind.SELL), null);
				state.recordRun(new AlertKey(verdict.isin(), AlertKey.Kind.BUY), null);
				continue;
			}
			AlertKey key = AlertKey.of(verdict);
			// Standing on this side makes the other side's last alert old news: forget it, or a
			// return there is gated by a stale reading and crosses its line in silence.
			state.forget(opposite(key));
			BigDecimal reading = verdict.profitLossPercent();

			if (seeding) {
				state.record(key, reading);
				continue;
			}

			BigDecimal previous = state.last(key).orElse(null);
			if (Objects.isNull(previous)) {
				// The entry alert: nothing to measure from, so it fires with no streak started —
				// the first gated continuation is what opens the run at length one.
				state.record(key, reading);
				emitted.add(verdict);
				continue;
			}

			RealertLadderService.Decision decision = this.ladder.decide(
					state.run(key).orElse(null), previous, reading,
					laddersFor(verdict.action(), thresholds.realert()));
			state.recordRun(key, decision.run());
			if (decision.fire()) {
				state.record(key, reading);
				emitted.add(verdict);
				evidence.put(verdict.isin(), new RunEvidence(decision.run().direction(),
						decision.run().length(), decision.rung(), decision.gate()));
			}
		}

		state.markSeeded();
		return new Outcome(List.copyOf(emitted), state, Map.copyOf(evidence));
	}

	private static AlertKey opposite(AlertKey key) {
		return new AlertKey(key.isin(),
				key.kind() == AlertKey.Kind.SELL ? AlertKey.Kind.BUY : AlertKey.Kind.SELL);
	}

	private static RealertLadderService.Ladders laddersFor(Action action,
			VerdictProperties.RealertProperties realert) {
		LadderProperties pair = action == Action.BUY ? realert.buy() : realert.sell();
		return new RealertLadderService.Ladders(pair.up(), pair.down(),
				realert.runResetRetracePct());
	}
}
