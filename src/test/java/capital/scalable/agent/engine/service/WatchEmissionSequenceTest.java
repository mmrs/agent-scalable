package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.WatchItem;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Frozen emission sequences for the watch band, written against the pre-ladder code
 * (design D7) — the price-path counterpart of {@link RealertEmissionSequenceTest}.
 *
 * <p>{@code F} reported a move, {@code .} silent. The ladder refactor must reproduce
 * every pattern under one-rung ladders. Do not regenerate these from the code under test.
 */
class WatchEmissionSequenceTest {

	private static final String ISIN = "US88160R1014";

	private static final WatchBandService.Band BAND =
			new WatchBandService.Band(List.of(new BigDecimal("5.0")), List.of(new BigDecimal("3.0")), new BigDecimal("40"));

	private final WatchBandService band = new WatchBandService(new RealertLadderService());

	private static WatchItem at(String price) {
		return new WatchItem(ISIN, "Tesla", "TSLA",
				price == null ? null : new BigDecimal(price), "EUR", false);
	}

	private static WatchItem stale(String price) {
		return new WatchItem(ISIN, "Tesla", "TSLA", new BigDecimal(price), "EUR", true);
	}

	/** Runs the items through a shared state and returns the report pattern. */
	private String pattern(AlertState state, WatchItem... items) {
		StringBuilder fired = new StringBuilder();
		for (WatchItem item : items) {
			List<WatchBandService.Move> moves =
					this.band.evaluate(List.of(item), state, isin -> BAND, false).moves();
			fired.append(moves.isEmpty() ? '.' : 'F');
		}
		return fired.toString();
	}

	@Test
	@DisplayName("first sighting anchors silently; the band then gates from the anchor")
	void anchorThenBand() {
		assertThat(pattern(AlertState.of(java.util.Map.of()),
				at("100"), at("104.9"), at("105"), at("105"), at("101.85")))
				.as("anchor, +4.9% silent, +5% fires and re-anchors, 0% silent, -3% fires")
				.isEqualTo("..F.F");
	}

	@Test
	@DisplayName("up and down gates differ: -3% fires where +4% does not")
	void asymmetry() {
		AlertState state = AlertState.of(java.util.Map.of());
		assertThat(pattern(state,
				at("200"), at("208"), at("194"), at("201.76")))
				.as("anchor, +4% silent, -3% fires and re-anchors at 194, +4% silent")
				.isEqualTo("..F.");
	}

	@Test
	@DisplayName("a steady climb re-anchors on each fire and reports repeatedly")
	void steadyClimb() {
		assertThat(pattern(AlertState.of(java.util.Map.of()),
				at("100"), at("105"), at("110.25"), at("112"), at("115.7625")))
				.as("anchor, +5% fires, +5% fires, +1.6% silent, +5% from 110.25 fires")
				.isEqualTo(".FF.F");
	}

	@Test
	@DisplayName("stale quotes and missing prices are skipped without touching the anchor")
	void skipsLeaveTheAnchorAlone() {
		assertThat(pattern(AlertState.of(java.util.Map.of()),
				at("100"), stale("120"), at(null), at("105")))
				.as("anchor at 100, stale skipped, unpriced skipped, +5% from 100 fires")
				.isEqualTo("...F");
	}
}
