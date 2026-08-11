package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.ExtremeTracker;
import capital.scalable.agent.engine.service.RealertGate;
import capital.scalable.agent.engine.service.StatePruner;
import capital.scalable.agent.engine.service.VerdictEngine;
import capital.scalable.agent.engine.service.WatchBand;
import capital.scalable.agent.schedule.model.Announcement;
import capital.scalable.agent.schedule.repository.AlertJournal;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;

/**
 * One intraday cycle: read positions, judge them, and say only what has not been said.
 *
 * <p>Replaces the cron-invoked script. The ordering below is not incidental — it is the whole
 * safety argument, assembled from pieces that each enforce one part of it:
 *
 * <ol>
 * <li>market hours decide whether to run at all, and a skip is always explained;
 * <li>the previous alert state is read, and an unreadable store stops the cycle rather than
 * looking like a clean slate;
 * <li>verdicts are computed by a pure engine;
 * <li>the re-alert gate decides what is worth repeating;
 * <li>the new state is persisted <b>before</b> anything is delivered.
 * </ol>
 */
@RequiredArgsConstructor
public class MonitorCycle {

	/** What one cycle did, so a quiet run is still explicable. */
	public record Outcome(boolean ran, String reason, int evaluated, int alerted, long missed,
			int watchMoves, int forgotten) {

		static Outcome skipped(String reason, long missed) {
			return new Outcome(false, reason, 0, 0, missed, 0, 0);
		}
	}

	private final MarketHours marketHours;

	private final VerdictEngine engine;

	private final RealertGate gate;

	private final WatchBand watchBand;

	private final StatePruner pruner;

	private final ExtremeTracker extremes;

	private final AlertJournal journal;

	private final CycleStateRepository cycles;

	private final ExtremeStateRepository extremeStore;

	private final AgentProperties properties;

	private final InstrumentSettings instruments;

	/** Null for a muted instrument, or for none at all when watching is off. */
	private WatchBand.Band bandFor(String isin) {
		if (!Boolean.TRUE.equals(this.properties.watch().enabled())) {
			// The switch was bound and never read, so turning watching off changed nothing and
			// said nothing. The Python engine gates the whole watchlist on it.
			return null;
		}
		return this.instruments.forIsin(isin).isMuted() ? null
				: new WatchBand.Band(this.properties.watch().upPercent(),
						this.properties.watch().downPercent());
	}

	/**
	 * The skip {@link #run} would answer, or null when a cycle should actually happen.
	 *
	 * <p>Exists so the caller can ask <em>before</em> taking the broker snapshot. The snapshot is
	 * four broker reads and needs a Secure Enclave signature, so taking it first meant reading a
	 * real account every minute of a closed weekend — and any locked screen in that time turned
	 * into a spurious failure alarm, since signing is refused while the session is locked.
	 */
	public Outcome skipIfClosed(Instant now, boolean force) {
		MarketHours.Decision decision = this.marketHours.decide(now);
		if (decision.shouldRun() || force) {
			return null;
		}
		return Outcome.skipped(decision.reason(),
				this.marketHours.missedCycles(this.cycles.lastCompleted(), now));
	}

	/**
	 * @param holdings positions to judge; already filtered, since an unpriced holding is reported
	 *     as an issue rather than evaluated
	 * @param deliver called with what should be announced, after the state is safely stored
	 * @param force ignore market hours, for an explicit manual run
	 */
	public Outcome run(Instant now, List<Holding> holdings, List<WatchItem> watchlist,
			Consumer<List<Announcement>> deliver, Consumer<List<WatchBand.Move>> deliverMoves,
			boolean force) {
		long missed = this.marketHours.missedCycles(this.cycles.lastCompleted(), now);

		MarketHours.Decision decision = this.marketHours.decide(now);
		if (!decision.shouldRun() && !force) {
			// Deliberately NOT recorded. A skipped cycle monitored nothing, and recording one
			// moves the timestamp that coverage is measured from — so the first weekend after an
			// outage would erase it. Nothing is needed here to keep weekends quiet: missedCycles
			// already counts market-hour intervals only, so a closed weekend contributes zero on
			// its own.
			return Outcome.skipped(decision.reason(), missed);
		}

		AlertState state = this.journal.begin();

		// Same override wiring as the snapshot path: a muted holding still gets a verdict but
		// never alerts, and a holding may carry its own thresholds. Evaluating with the global
		// line here made the two paths disagree — status showed a mute the monitor ignored.
		List<Verdict> verdicts = this.engine.rank(holdings.stream()
				.map(holding -> {
					var overrides = this.instruments.forIsin(holding.isin());
					return this.engine.evaluate(holding,
							overrides.applyTo(this.properties.verdict()),
							overrides.isMuted(), overrides.note());
				})
				.toList());

		// Captured before the gate, which records this cycle's readings into the same state: after
		// it runs, "the reading at the last alert" is this one.
		Map<String, BigDecimal> previousReadings = new HashMap<>();
		for (Verdict verdict : verdicts) {
			if (verdict.action() == Action.HOLD) {
				continue;   // a HOLD has no key; nothing was ever recorded for one
			}
			state.last(AlertKey.of(verdict))
					.ifPresent(reading -> previousReadings.put(verdict.isin(), reading));
		}

		// Captured before the gate: apply() seeds the state, so isFresh() is always false after
		// it runs. Benign while extremes live in memory (an empty map seeds itself), but the
		// moment they are persisted, a fresh state would re-fire every known extreme as new.
		boolean seeding = state.isFresh();

		RealertGate.Outcome gated =
				this.gate.apply(verdicts, state, this.properties.verdict(), null);

		// Watchlist names share the same state and the same seed-on-first-run behaviour, so both
		// are decided before anything is persisted or sent.
		WatchBand.Outcome moved = this.watchBand.evaluate(watchlist, gated.state(),
				isin -> bandFor(isin), null);

		// Pruned after both gates have read the state and before it is written, so a reading is
		// never dropped while something still needs it this cycle.
		// Runs every cycle, alert or not: a high set on a quiet day is still a high. It never
		// causes a message — the flags only decorate one already being sent.
		Map<String, BigDecimal> prices = new HashMap<>();
		holdings.forEach(holding -> prices.put(holding.isin(), holding.price()));
		watchlist.forEach(item -> prices.put(item.isin(), item.price()));
		ExtremeTracker.Outcome records = this.extremes.update(this.extremeStore.load(), prices,
				now, seeding);

		StatePruner.Result pruned = this.pruner.prune(moved.state(), holdings, watchlist);

		// Pruned against the same live set as the alert state, then persisted BEFORE anything is
		// delivered — the same ordering argument the journal makes. Pruning here is not
		// housekeeping: an instrument sold last year keeping a durable high would decorate its
		// re-purchase with a record from a position that no longer exists.
		Set<String> live = new HashSet<>();
		holdings.forEach(holding -> live.add(holding.isin()));
		watchlist.forEach(item -> live.add(item.isin()));
		this.extremeStore.save(this.extremes.prune(records.extremes(), live));

		List<Announcement> announcements = gated.emitted().stream().map(verdict -> {
			ExtremeTracker.Flags flags = ExtremeTracker.flagsFor(records.flags(), verdict.isin());
			return new Announcement(verdict, previousReadings.get(verdict.isin()),
					flags.newHigh(), flags.newLow());
		}).toList();

		this.journal.commit(moved.state(), gated.emitted(), announcements, deliver);
		deliverMoves.accept(moved.moves());
		this.cycles.recordCompleted(now);

		return new Outcome(true, force && !decision.shouldRun() ? "forced" : decision.reason(),
				verdicts.size(), gated.emitted().size(), missed, moved.moves().size(),
				pruned.total());
	}
}
