package capital.scalable.agent.engine;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Alert state may never expire (design D10), so pruning is the only thing bounding it. That makes
 * both directions dangerous: never pruning grows without limit, and pruning too eagerly resets
 * baselines and re-announces the whole portfolio.
 */
class StatePrunerTest {

	private static final String HELD = "US0378331005";

	private static final String SOLD = "US5951121038";

	private static final String WATCHED = "US88160R1014";

	private static final String DROPPED = "NL0010273215";

	private final StatePruner pruner = new StatePruner();

	private static Holding holding(String isin) {
		return new Holding(isin, "Name", null, BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ONE, "EUR");
	}

	private static WatchItem watched(String isin) {
		return new WatchItem(isin, "Name", null, BigDecimal.TEN, "EUR", false);
	}

	private static AlertState populated() {
		return AlertState.of(Map.of(
				HELD + "|SELL", new BigDecimal("12"),
				SOLD + "|SELL", new BigDecimal("8"),
				SOLD + "|BUY", new BigDecimal("-11"),
				WatchBand.key(WATCHED), new BigDecimal("100"),
				WatchBand.key(DROPPED), new BigDecimal("50")));
	}

	@Test
	@DisplayName("readings for a sold position are forgotten")
	void soldPositionsAreForgotten() {
		AlertState state = populated();

		StatePruner.Result result = this.pruner.prune(state, List.of(holding(HELD)),
				List.of(watched(WATCHED)));

		assertThat(state.last(SOLD + "|SELL")).isEmpty();
		assertThat(state.last(SOLD + "|BUY")).isEmpty();
		assertThat(result.holdingReadings()).isEqualTo(2);
	}

	@Test
	@DisplayName("an anchor for a removed watchlist name is forgotten")
	void removedWatchNamesAreForgotten() {
		AlertState state = populated();

		StatePruner.Result result = this.pruner.prune(state, List.of(holding(HELD)),
				List.of(watched(WATCHED)));

		assertThat(state.last(WatchBand.key(DROPPED))).isEmpty();
		assertThat(result.watchAnchors()).isEqualTo(1);
	}

	@Test
	@DisplayName("what is still held or watched is kept")
	void liveSubjectsAreKept() {
		AlertState state = populated();
		this.pruner.prune(state, List.of(holding(HELD)), List.of(watched(WATCHED)));

		assertThat(state.last(HELD + "|SELL")).isPresent();
		assertThat(state.last(WatchBand.key(WATCHED))).isPresent();
	}

	@Test
	@DisplayName("an empty holdings response prunes nothing — a blip is not a liquidation")
	void emptyHoldingsPrunesNothing() {
		// Wiping here would reset every baseline and re-announce the entire portfolio next cycle.
		AlertState state = populated();

		StatePruner.Result result = this.pruner.prune(state, List.of(), List.of(watched(WATCHED)));

		assertThat(result.holdingReadings()).isZero();
		assertThat(state.last(SOLD + "|SELL")).isPresent();
	}

	@Test
	@DisplayName("an empty watchlist response prunes no anchors")
	void emptyWatchlistPrunesNothing() {
		AlertState state = populated();

		StatePruner.Result result = this.pruner.prune(state, List.of(holding(HELD)), List.of());

		assertThat(result.watchAnchors()).isZero();
		assertThat(state.last(WatchBand.key(DROPPED))).isPresent();
	}

	@Test
	@DisplayName("holdings and watch anchors are pruned independently")
	void categoriesAreIndependent() {
		// An empty response for one must not stop the other being tidied.
		AlertState state = populated();

		StatePruner.Result result = this.pruner.prune(state, List.of(), List.of(watched(WATCHED)));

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

		assertThat(state.last(WatchBand.key(DROPPED))).isEmpty();
	}
}
