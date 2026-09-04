package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Run;
import capital.scalable.agent.engine.model.WatchItem;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Alert state may never expire (design D10), so pruning is the only thing bounding it. That makes
 * both directions dangerous: never pruning grows without limit, and pruning too eagerly resets
 * baselines and re-announces the whole portfolio.
 */
class StatePrunerServiceTest {

	private static final String HELD = "US0378331005";

	private static final String SOLD = "US5951121038";

	private static final String WATCHED = "US88160R1014";

	private static final String DROPPED = "NL0010273215";

	private final StatePrunerService pruner = new StatePrunerService();

	private static Holding holding(String isin) {
		return new Holding(isin, "Name", null, BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ONE, "EUR");
	}

	private static WatchItem watched(String isin) {
		return new WatchItem(isin, "Name", null, BigDecimal.TEN, "EUR", false);
	}

	private static AlertState populated() {
		return AlertState.of(Map.of(
				new AlertKey(HELD, AlertKey.Kind.SELL), new BigDecimal("12"),
				new AlertKey(SOLD, AlertKey.Kind.SELL), new BigDecimal("8"),
				new AlertKey(SOLD, AlertKey.Kind.BUY), new BigDecimal("-11"),
				AlertKey.watchAnchor(WATCHED), new BigDecimal("100"),
				AlertKey.watchAnchor(DROPPED), new BigDecimal("50")));
	}

	@Test
	@DisplayName("a pruned key takes its streak with it; a live key keeps its own")
	void runsGoWithTheirKeys() {
		AlertState state = populated();
		state.recordRun(new AlertKey(SOLD, AlertKey.Kind.SELL),
				new Run(Run.Direction.UP, 3, new BigDecimal("5"), new BigDecimal("8")));
		state.recordRun(new AlertKey(HELD, AlertKey.Kind.SELL),
				new Run(Run.Direction.UP, 2, new BigDecimal("10"), new BigDecimal("12")));

		this.pruner.prune(state, List.of(holding(HELD)), List.of(watched(WATCHED)));

		assertThat(state.run(new AlertKey(SOLD, AlertKey.Kind.SELL)))
				.as("a pruned key takes its streak with it").isEmpty();
		assertThat(state.run(new AlertKey(HELD, AlertKey.Kind.SELL)))
				.as("a live key keeps its streak").isPresent();
	}

	@Test
	@DisplayName("a present-but-unpriced name keeps its readings, its anchor and its streak")
	void unpricedIsNotGone() {
		AlertState state = populated();
		state.recordRun(new AlertKey(SOLD, AlertKey.Kind.SELL),
				new Run(Run.Direction.UP, 3, new BigDecimal("5"), new BigDecimal("8")));

		// SOLD and DROPPED arrive named but without a price this cycle. The lists are non-empty,
		// so the blip guard never fires — only the unpriced set can save their state.
		StatePrunerService.Result pruned = this.pruner.prune(state,
				List.of(holding(HELD)), List.of(watched(WATCHED)), Set.of(SOLD, DROPPED));

		assertThat(pruned.total()).isZero();
		assertThat(state.last(new AlertKey(SOLD, AlertKey.Kind.SELL)))
				.as("the realert baseline survives a one-cycle quote blip").isPresent();
		assertThat(state.run(new AlertKey(SOLD, AlertKey.Kind.SELL))).isPresent();
		assertThat(state.last(AlertKey.watchAnchor(DROPPED)))
				.as("the watch anchor survives, so the move stays measured from where it was")
				.isPresent();
	}

	@Test
	@DisplayName("the empty-response guard protects runs exactly as it protects readings")
	void emptyResponseKeepsRuns() {
		AlertState state = populated();
		state.recordRun(new AlertKey(HELD, AlertKey.Kind.SELL),
				new Run(Run.Direction.UP, 2, new BigDecimal("10"), new BigDecimal("12")));

		this.pruner.prune(state, List.of(), List.of());

		assertThat(state.run(new AlertKey(HELD, AlertKey.Kind.SELL)))
				.as("a blip must not reset every streak").isPresent();
	}

	@Test
	@DisplayName("readings for a sold position are forgotten")
	void soldPositionsAreForgotten() {
		AlertState state = populated();

		StatePrunerService.Result result = this.pruner.prune(state, List.of(holding(HELD)),
				List.of(watched(WATCHED)));

		assertThat(state.last(new AlertKey(SOLD, AlertKey.Kind.SELL))).isEmpty();
		assertThat(state.last(new AlertKey(SOLD, AlertKey.Kind.BUY))).isEmpty();
		assertThat(result.holdingReadings()).isEqualTo(2);
	}

	@Test
	@DisplayName("an anchor for a removed watchlist name is forgotten")
	void removedWatchNamesAreForgotten() {
		AlertState state = populated();

		StatePrunerService.Result result = this.pruner.prune(state, List.of(holding(HELD)),
				List.of(watched(WATCHED)));

		assertThat(state.last(AlertKey.watchAnchor(DROPPED))).isEmpty();
		assertThat(result.watchAnchors()).isEqualTo(1);
	}

	@Test
	@DisplayName("what is still held or watched is kept")
	void liveSubjectsAreKept() {
		AlertState state = populated();
		this.pruner.prune(state, List.of(holding(HELD)), List.of(watched(WATCHED)));

		assertThat(state.last(new AlertKey(HELD, AlertKey.Kind.SELL))).isPresent();
		assertThat(state.last(AlertKey.watchAnchor(WATCHED))).isPresent();
	}

	@Test
	@DisplayName("an empty holdings response prunes nothing — a blip is not a liquidation")
	void emptyHoldingsPrunesNothing() {
		// Wiping here would reset every baseline and re-announce the entire portfolio next cycle.
		AlertState state = populated();

		StatePrunerService.Result result = this.pruner.prune(state, List.of(), List.of(watched(WATCHED)));

		assertThat(result.holdingReadings()).isZero();
		assertThat(state.last(new AlertKey(SOLD, AlertKey.Kind.SELL))).isPresent();
	}

	@Test
	@DisplayName("an empty watchlist response prunes no anchors")
	void emptyWatchlistPrunesNothing() {
		AlertState state = populated();

		StatePrunerService.Result result = this.pruner.prune(state, List.of(holding(HELD)), List.of());

		assertThat(result.watchAnchors()).isZero();
		assertThat(state.last(AlertKey.watchAnchor(DROPPED))).isPresent();
	}

	@Test
	@DisplayName("holdings and watch anchors are pruned independently")
	void categoriesAreIndependent() {
		// An empty response for one must not stop the other being tidied.
		AlertState state = populated();

		StatePrunerService.Result result = this.pruner.prune(state, List.of(), List.of(watched(WATCHED)));

		assertThat(result.holdingReadings()).isZero();
		assertThat(result.watchAnchors()).isEqualTo(1);
	}

	@Test
	@DisplayName("pruning twice forgets nothing further")
	void pruningIsIdempotent() {
		AlertState state = populated();
		this.pruner.prune(state, List.of(holding(HELD)), List.of(watched(WATCHED)));

		assertThat(this.pruner.prune(state, List.of(holding(HELD)), List.of(watched(WATCHED)))
				.total()).isZero();
	}

	@Test
	@DisplayName("a re-added name starts a fresh anchor rather than resuming an old one")
	void reAddedNameStartsFresh() {
		// Measuring from a months-old price would report a move that was never worth reporting.
		AlertState state = populated();
		this.pruner.prune(state, List.of(holding(HELD)), List.of(watched(WATCHED)));

		assertThat(state.last(AlertKey.watchAnchor(DROPPED))).isEmpty();
	}
}
