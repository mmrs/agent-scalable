package capital.scalable.agent.schedule.service;

import capital.scalable.agent.schedule.exception.StoreUnavailableException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.ExtremeTrackerService;
import capital.scalable.agent.engine.service.RealertGateService;
import capital.scalable.agent.engine.service.StatePrunerService;
import capital.scalable.agent.engine.service.VerdictEngineService;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.schedule.model.Announcement;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;

import com.mongodb.MongoWriteConcernException;
import lombok.extern.slf4j.Slf4j;

import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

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
@Slf4j
@Service
public class MonitorCycleService {

	/** What one cycle did, so a quiet run is still explicable. */
	public record Outcome(boolean ran, String reason, int evaluated, int alerted, long missed,
			int watchMoves, int forgotten) {

		static Outcome skipped(String reason, long missed) {
			return new Outcome(false, reason, 0, 0, missed, 0, 0);
		}
	}

	private final MarketHoursService marketHours;

	private final VerdictEngineService engine;

	private final RealertGateService gate;

	private final WatchBandService watchBand;

	private final StatePrunerService pruner;

	private final ExtremeTrackerService extremes;

	private final AlertJournalService journal;

	private final CycleStateRepository cycles;

	private final ExtremeStateRepository extremeStore;

	private final LiveSettings settings;

	private final InstrumentSettings instruments;

	/** Null for a muted instrument — which ends its streak, unlike the watch switch. */
	private WatchBandService.Band bandFor(String isin) {
		return this.instruments.forIsin(isin).isMuted() ? null
				: new WatchBandService.Band(this.settings.watch().up(),
						this.settings.watch().down(),
						this.settings.watch().runResetRetracePct());
	}

	/**
	 * The skip {@link #run} would answer, or null when a cycle should actually happen.
	 *
	 * <p>Exists so the caller can ask <em>before</em> taking the broker snapshot. The snapshot is four
	 * broker reads and needs a Secure Enclave signature, so taking it first meant reading a real account
	 * every minute of a closed weekend — and any locked screen became a spurious failure alarm.
	 */
	public Outcome skipIfClosed(Instant now, boolean force) {
		MarketHoursService.Decision decision = this.marketHours.decide(now);
		if (decision.shouldRun() || force) {
			return null;
		}
		return Outcome.skipped(decision.reason(),
				this.marketHours.missedCycles(this.cycles.lastCompleted(), now));
	}

	/**
	 * A skip for a reason other than the calendar, counted the same way.
	 *
	 * <p>Shares {@link #skipIfClosed}'s missed-cycle arithmetic rather than reporting zero: a
	 * cool-off happens during market hours, so those are exactly the cycles coverage must count.
	 */
	public Outcome skipFor(String reason, Instant now) {
		return Outcome.skipped(reason,
				this.marketHours.missedCycles(this.cycles.lastCompleted(), now));
	}

	/**
	 * @param holdings positions to judge; already filtered, since an unpriced holding is reported
	 *     as an issue rather than evaluated
	 * @param deliver called with what should be announced, after the state is safely stored
	 * @param force ignore market hours, for an explicit manual run
	 */
	public Outcome run(Instant now, List<Holding> holdings, List<WatchItem> watchlist,
			Consumer<List<Announcement>> deliver, Consumer<List<WatchBandService.Move>> deliverMoves,
			boolean force) {
		return run(now, holdings, watchlist, Set.of(), deliver, deliverMoves, force);
	}

	/**
	 * @param unpriced ISINs the broker named without a price this cycle — kept out of every prune,
	 *     because a name that is present-but-unpriced is not a name that is gone
	 */
	public Outcome run(Instant now, List<Holding> holdings, List<WatchItem> watchlist,
			Set<String> unpriced, Consumer<List<Announcement>> deliver,
			Consumer<List<WatchBandService.Move>> deliverMoves, boolean force) {
		long missed = this.marketHours.missedCycles(this.cycles.lastCompleted(), now);

		MarketHoursService.Decision decision = this.marketHours.decide(now);
		if (!decision.shouldRun() && !force) {
			// Deliberately NOT recorded. A skipped cycle monitored nothing, and recording one moves
			// the timestamp coverage is measured from — so the first weekend after an outage would
			// erase it. missedCycles already counts market-hour intervals, so a weekend costs zero.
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
							overrides.applyTo(this.settings.verdict()),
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

		RealertGateService.Outcome gated =
				this.gate.apply(verdicts, state, this.settings.verdict(), null);

		// Watchlist names share the same state and the same seed-on-first-run behaviour, so both
		// are decided before anything is persisted or sent.
		//
		// The watch switch skips the whole path with the state untouched: off is not "every name
		// muted", so anchors and streaks resume where they were when it is turned back on.
		WatchBandService.Outcome moved = Boolean.TRUE.equals(this.settings.watch().enabled())
				? this.watchBand.evaluate(watchlist, gated.state(), isin -> bandFor(isin), null)
				: new WatchBandService.Outcome(List.of(), gated.state());

		// Pruned after both gates have read the state and before it is written, so a reading is
		// never dropped while something still needs it this cycle.
		//
		// Runs every cycle, alert or not: a high set on a quiet day is still a high. It never
		// causes a message — the flags only decorate one already being sent.
		Map<String, BigDecimal> prices = new HashMap<>();
		holdings.forEach(holding -> prices.put(holding.isin(), holding.price()));
		watchlist.forEach(item -> prices.put(item.isin(), item.price()));
		Map<String, ExtremeTrackerService.Extreme> knownExtremes = this.extremeStore.load();
		ExtremeTrackerService.Outcome records = this.extremes.update(knownExtremes, prices,
				now, seeding);

		StatePrunerService.Result pruned = this.pruner.prune(moved.state(), holdings, watchlist,
				unpriced);
		if (pruned.total() > 0) {
			log.info("Pruned {} holding reading(s) and {} watch anchor(s) for instruments no longer "
					+ "held or watched", pruned.holdingReadings(), pruned.watchAnchors());
		}

		// Pruned against the same live set as the alert state, then persisted BEFORE anything is delivered —
		// the same ordering argument the journal makes. Not housekeeping: an instrument sold last year
		// keeping a durable high would decorate its re-purchase with a record from a position long gone.
		Set<String> held = new HashSet<>();
		holdings.forEach(holding -> held.add(holding.isin()));
		Set<String> watched = new HashSet<>();
		watchlist.forEach(item -> watched.add(item.isin()));
		if (held.isEmpty() && !watched.isEmpty()) {
			// Nothing is pruned on this cycle. Logged because empty holdings beside a watchlist
			// is the broker misreporting, and it was silent the day it wiped every holding's record.
			log.warn("Broker returned no holdings beside {} watchlist name(s) and {} unpriced; "
					+ "treated as a blip, nothing is pruned this cycle", watched.size(),
					unpriced.size());
		}
		Map<String, ExtremeTrackerService.Extreme> kept =
				this.extremes.prune(records.extremes(), held, watched, unpriced);
		Set<String> forgotten = new HashSet<>(records.extremes().keySet());
		forgotten.removeAll(kept.keySet());
		if (!forgotten.isEmpty()) {
			log.warn("Forgetting the high/low of {} instrument(s) no longer held or watched: {} "
					+ "({} held, {} watched, {} unpriced this cycle)", forgotten.size(),
					forgotten.stream().sorted().toList(), held.size(), watched.size(), unpriced.size());
		}
		persistExtremes(knownExtremes, kept);

		List<Announcement> announcements = gated.emitted().stream().map(verdict -> {
			ExtremeTrackerService.Flags flags = ExtremeTrackerService.flagsFor(records.flags(), verdict.isin());
			return new Announcement(verdict, previousReadings.get(verdict.isin()),
					flags.newHigh(), flags.newLow(), gated.evidence().get(verdict.isin()));
		}).toList();

		if (!this.journal.commit(moved.state(), gated.emitted(), announcements, deliver)
				&& !moved.moves().isEmpty()) {
			throw new StoreUnavailableException("Could not record " + moved.moves().size()
					+ " watchlist move(s) before sending. Nothing was sent.", null);
		}
		deliverMoves.accept(moved.moves());
		recordCompleted(now);

		return new Outcome(true, force && !decision.shouldRun() ? "forced" : decision.reason(),
				verdicts.size(), gated.emitted().size(), missed, moved.moves().size(),
				pruned.total());
	}

	/**
	 * A record the replica set could not confirm must not cost the whole cycle.
	 *
	 * <p>A shared cluster can time out replicating this write, and letting the exception through
	 * takes the cycle with it — verdicts and alerts both lost to a write the primary had already
	 * applied. A write concern timeout is a missing acknowledgement, not a missing write.
	 *
	 * <p>Only that one failure is swallowed. This runs before anything is delivered, so a store
	 * that is genuinely unreachable must still stop the cycle here.
	 *
	 * <p>Extremes decorate an alert with 🔺/🔻; the alert itself is worth more than the
	 * decoration, and the next cycle rewrites them anyway.
	 */
	private void persistExtremes(Map<String, ExtremeTrackerService.Extreme> previous,
			Map<String, ExtremeTrackerService.Extreme> next) {
		try {
			this.extremeStore.save(previous, next);
		}
		catch (DataAccessException ex) {
			if (!(ex.getCause() instanceof MongoWriteConcernException)) {
				throw ex;
			}
			log.warn("Extremes were written but not confirmed by the replica set; "
					+ "the cycle continues and the next one rewrites them.", ex);
		}
	}

	/**
	 * The cycle's receipt, and the last thing it writes. Never throws, for the same reason
	 * {@code AlertArchiveService#append} does not: the alerts have already gone out by the time
	 * this runs, so failing here achieves nothing except making the next run look overdue.
	 *
	 * <p>A write concern timeout here reported as a failed cycle raises a MONITOR DOWN and
	 * RECOVERED pair describing an outage that never happened.
	 *
	 * <p>Losing the stamp costs a stale {@code lastCompleted} that the next cycle overwrites. A
	 * store that is really gone still fails loudly — on the read at the top of the next cycle.
	 */
	private void recordCompleted(Instant now) {
		try {
			this.cycles.recordCompleted(now);
		}
		catch (RuntimeException ex) {
			log.warn("Could not stamp the cycle as completed ({}). Its work was still done and "
					+ "delivered; the next cycle stamps a fresh time.", ex.getMessage());
		}
	}

}
