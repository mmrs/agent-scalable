package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.WatchItem;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The watchlist says only "this moved". It has no cost basis, so it can never produce a verdict —
 * and its first sighting must stay silent, which is the opposite of how held positions behave.
 */
class WatchBandServiceTest {

	private static final String ISIN = "US88160R1014";

	private static final WatchBandService.Band BAND =
			new WatchBandService.Band(List.of(new BigDecimal("5.0")), List.of(new BigDecimal("3.0")), new BigDecimal("40"));

	private final WatchBandService band = new WatchBandService(new RealertLadderService());

	private static WatchItem item(String price, boolean stale) {
		return new WatchItem(ISIN, "Tesla", "TSLA",
				price == null ? null : new BigDecimal(price), "EUR", stale);
	}

	private static AlertState anchoredAt(String price) {
		return AlertState.of(Map.of(AlertKey.watchAnchor(ISIN), new BigDecimal(price)));
	}

	private WatchBandService.Outcome run(AlertState state, WatchItem item) {
		return this.band.evaluate(List.of(item), state, isin -> BAND, null);
	}

	@Nested
	@DisplayName("establishing the anchor")
	class FirstSighting {

		@Test
		@DisplayName("a name never seen before is silent, and only records where to measure from")
		void firstSightingIsSilent() {
			WatchBandService.Outcome outcome = run(AlertState.of(Map.of()), item("100", false));

			assertThat(outcome.moves()).isEmpty();
			assertThat(outcome.state().last(AlertKey.watchAnchor(ISIN)))
					.hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("100"));
		}

		@Test
		@DisplayName("a seeding run establishes anchors without reporting moves")
		void seedingReportsNothing() {
			WatchBandService.Outcome outcome = WatchBandServiceTest.this.band.evaluate(
					List.of(item("200", false)), anchoredAt("100"), isin -> BAND, true);
			assertThat(outcome.moves()).isEmpty();
		}
	}

	@Nested
	@DisplayName("the band")
	class Band {

		@Test
		@DisplayName("a move inside the band is quiet")
		void insideBandIsQuiet() {
			assertThat(run(anchoredAt("100"), item("104", false)).moves()).isEmpty();
		}

		@Test
		@DisplayName("a move exactly at the band fires")
		void exactlyAtBandFires() {
			assertThat(run(anchoredAt("100"), item("105", false)).moves()).hasSize(1);
		}

		@Test
		@DisplayName("up and down carry different gates")
		void directionsDiffer() {
			// Down needs 3%, up needs 5%: -4% fires, +4% does not.
			assertThat(run(anchoredAt("100"), item("96", false)).moves()).hasSize(1);
			assertThat(run(anchoredAt("100"), item("104", false)).moves()).isEmpty();
		}

		@Test
		@DisplayName("the reported move is what the gate actually tested")
		void reportedMoveMatchesTheTest() {
			WatchBandService.Move move = run(anchoredAt("100"), item("110", false)).moves().get(0);
			assertThat(move.movePercent()).isEqualByComparingTo("10");
			assertThat(move.anchor()).isEqualByComparingTo("100");
			assertThat(move.thresholdPercent()).isEqualByComparingTo("5.0");
		}
	}

	@Nested
	@DisplayName("the anchor moves")
	class AnchorMoves {

		@Test
		@DisplayName("after firing, the next move is measured from the alerting price")
		void anchorFollowsTheAlert() {
			AlertState state = anchoredAt("100");
			run(state, item("110", false));

			assertThat(state.last(AlertKey.watchAnchor(ISIN)))
					.hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("110"));
			// 114 is +14% from the original anchor but only +3.6% from 110, so it stays quiet.
			assertThat(run(state, item("114", false)).moves()).isEmpty();
		}

		@Test
		@DisplayName("a steady climb reports repeatedly rather than once")
		void steadyClimbRepeats() {
			AlertState state = anchoredAt("100");
			int fired = 0;
			for (String price : List.of("106", "112", "119", "126")) {
				fired += run(state, item(price, false)).moves().size();
			}
			assertThat(fired).isEqualTo(4);
		}
	}

	@Nested
	@DisplayName("what is skipped")
	class Skipped {

		@Test
		@DisplayName("a stale quote is skipped, not compared")
		void staleQuoteIsSkipped() {
			// A frozen quote unfreezes in one jump, which would read as an intraday move that
			// never happened.
			assertThat(run(anchoredAt("100"), item("150", true)).moves()).isEmpty();
		}

		@Test
		@DisplayName("a muted name is skipped")
		void mutedIsSkipped() {
			WatchBandService.Outcome outcome = WatchBandServiceTest.this.band.evaluate(
					List.of(item("150", false)), anchoredAt("100"), isin -> null, null);
			assertThat(outcome.moves()).isEmpty();
		}

		@Test
		@DisplayName("a missing or non-positive price is skipped rather than dividing by zero")
		void nonPositivePriceIsSkipped() {
			assertThat(run(anchoredAt("100"), item(null, false)).moves()).isEmpty();
			assertThat(run(anchoredAt("100"), item("0", false)).moves()).isEmpty();
		}

		@Test
		@DisplayName("a non-positive anchor is re-established rather than divided by")
		void nonPositiveAnchorIsReset() {
			AlertState state = anchoredAt("0");
			assertThat(run(state, item("100", false)).moves()).isEmpty();
			assertThat(state.last(AlertKey.watchAnchor(ISIN)))
					.hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("100"));
		}
	}
}
