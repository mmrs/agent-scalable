package capital.scalable.agent.engine.service;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;

import org.springframework.stereotype.Service;

/**
 * Forgets readings whose instrument is gone.
 *
 * <p>Alert state may never expire — the re-alert gates measure from the last alert fired, so a TTL
 * would re-fire alerts the user has already seen (design D10). Pruning is therefore the <em>only</em>
 * thing that bounds this collection: without it every instrument ever held or watched keeps a
 * reading forever.
 *
 * <p>The important safeguard is the empty guard. A successful-but-empty broker response is far more
 * likely a blip than "you sold everything", and pruning on it would silently reset every baseline —
 * so the next cycle would re-announce the entire portfolio. Nothing is dropped when there are no
 * subjects to compare against; the stale keys are inert and clear on the next cycle that has data.
 */
@Service
public class StatePruner {

	/** What was forgotten, so a large prune is visible rather than silent. */
	public record Result(int holdingReadings, int watchAnchors) {

		public int total() {
			return this.holdingReadings + this.watchAnchors;
		}
	}

	public Result prune(AlertState state, List<Holding> holdings, List<WatchItem> watchlist) {
		int readings = pruneHoldingReadings(state, holdings);
		int anchors = pruneWatchAnchors(state, watchlist);
		return new Result(readings, anchors);
	}

	private static int pruneHoldingReadings(AlertState state, List<Holding> holdings) {
		if (holdings.isEmpty()) {
			return 0;   // a blip, not a liquidation
		}
		Set<String> live = holdings.stream().map(Holding::isin).collect(Collectors.toSet());

		return dropWhere(state, key -> key.kind() != AlertKey.Kind.WATCHANCHOR
				&& !live.contains(key.isin()));
	}

	private static int pruneWatchAnchors(AlertState state, List<WatchItem> watchlist) {
		if (watchlist.isEmpty()) {
			return 0;
		}
		Set<String> live = watchlist.stream().map(WatchItem::isin).collect(Collectors.toSet());

		// Re-adding a name later starts a fresh anchor, which is the honest reading: it is a new
		// thing to watch, and measuring from a months-old price would report a move that was never
		// worth reporting at the time.
		return dropWhere(state, key -> key.kind() == AlertKey.Kind.WATCHANCHOR
				&& !live.contains(key.isin()));
	}

	private static int dropWhere(AlertState state, Predicate<AlertKey> stale) {
		List<AlertKey> doomed = state.readings().keySet().stream().filter(stale).toList();
		doomed.forEach(state::forget);
		return doomed.size();
	}
}
