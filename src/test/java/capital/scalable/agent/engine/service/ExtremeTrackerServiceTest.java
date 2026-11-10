package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A running high and low. The danger is not getting the arithmetic wrong — it is letting this
 * become a reason to send a message, which would notify on every upward tick of a rising position.
 */
class ExtremeTrackerServiceTest {

	private static final String ISIN = "US0378331005";

	private static final Instant T0 = Instant.parse("2026-08-09T10:00:00Z");

	private final ExtremeTrackerService tracker = new ExtremeTrackerService();

	private static Map<String, BigDecimal> price(String value) {
		return Map.of(ISIN, new BigDecimal(value));
	}

	@Nested
	@DisplayName("first sighting")
	class FirstSighting {

		@Test
		@DisplayName("seeds silently rather than declaring an all-time high on day one")
		void seedsSilently() {
			ExtremeTrackerService.Outcome outcome =
					ExtremeTrackerServiceTest.this.tracker.update(Map.of(), price("100"), T0, false);

			assertThat(outcome.flags()).isEmpty();
			assertThat(outcome.extremes().get(ISIN).high()).isEqualByComparingTo("100");
			assertThat(outcome.extremes().get(ISIN).low()).isEqualByComparingTo("100");
		}

		@Test
		@DisplayName("a seeding run records without reporting")
		void seedingRunIsSilent() {
			Map<String, ExtremeTrackerService.Extreme> known = Map.of(ISIN,
					new ExtremeTrackerService.Extreme(new BigDecimal("100"), T0, new BigDecimal("100"), T0));

			assertThat(ExtremeTrackerServiceTest.this.tracker.update(known, price("200"), T0, true).flags())
					.isEmpty();
		}
	}

	@Nested
	@DisplayName("setting records")
	class Records {

		private ExtremeTrackerService.Outcome from(String seedPrice, String thenPrice) {
			ExtremeTrackerService.Outcome seeded = ExtremeTrackerServiceTest.this.tracker
					.update(Map.of(), price(seedPrice), T0, false);
			return ExtremeTrackerServiceTest.this.tracker
					.update(seeded.extremes(), price(thenPrice), T0.plusSeconds(60), false);
		}

		@Test
		@DisplayName("a higher price sets a new high")
		void newHigh() {
			ExtremeTrackerService.Outcome outcome = from("100", "120");

			assertThat(ExtremeTrackerService.flagsFor(outcome.flags(), ISIN).newHigh()).isTrue();
			assertThat(outcome.extremes().get(ISIN).high()).isEqualByComparingTo("120");
			// The low is untouched, and so is when it was set.
			assertThat(outcome.extremes().get(ISIN).low()).isEqualByComparingTo("100");
			assertThat(outcome.extremes().get(ISIN).whenLow()).isEqualTo(T0);
		}

		@Test
		@DisplayName("a lower price sets a new low")
		void newLow() {
			ExtremeTrackerService.Outcome outcome = from("100", "80");

			assertThat(ExtremeTrackerService.flagsFor(outcome.flags(), ISIN).newLow()).isTrue();
			assertThat(outcome.extremes().get(ISIN).low()).isEqualByComparingTo("80");
		}

		@Test
		@DisplayName("a price inside the range sets nothing")
		void insideRangeIsQuiet() {
			ExtremeTrackerService.Outcome seeded = ExtremeTrackerServiceTest.this.tracker
					.update(Map.of(), price("100"), T0, false);
			ExtremeTrackerService.Outcome wider = ExtremeTrackerServiceTest.this.tracker
					.update(seeded.extremes(), price("120"), T0, false);

			assertThat(ExtremeTrackerServiceTest.this.tracker
					.update(wider.extremes(), price("110"), T0, false).flags()).isEmpty();
		}

		@Test
		@DisplayName("equalling a record does not set one")
		void equallingIsNotSetting() {
			assertThat(from("100", "100").flags()).isEmpty();
		}

		@Test
		@DisplayName("the record survives a quiet cycle")
		void recordSurvivesQuietCycles() {
			ExtremeTrackerService.Outcome high = from("100", "150");
			ExtremeTrackerService.Outcome quiet = ExtremeTrackerServiceTest.this.tracker
					.update(high.extremes(), price("120"), T0, false);

			assertThat(quiet.extremes().get(ISIN).high()).isEqualByComparingTo("150");
		}
	}

	@Nested
	@DisplayName("what is ignored")
	class Ignored {

		@Test
		@DisplayName("an absent or non-positive price sets no record")
		void badPricesAreIgnored() {
			Map<String, BigDecimal> prices = new HashMap<>();
			prices.put(ISIN, null);
			assertThat(ExtremeTrackerServiceTest.this.tracker.update(Map.of(), prices, T0, false)
					.extremes()).isEmpty();

			assertThat(ExtremeTrackerServiceTest.this.tracker
					.update(Map.of(), Map.of(ISIN, BigDecimal.ZERO), T0, false).extremes()).isEmpty();
		}
	}

	@Nested
	@DisplayName("pruning")
	class Pruning {

		@Test
		@DisplayName("instruments no longer held or watched are forgotten")
		void staleAreForgotten() {
			Map<String, ExtremeTrackerService.Extreme> known = Map.of(
					ISIN, new ExtremeTrackerService.Extreme(BigDecimal.TEN, T0, BigDecimal.ONE, T0),
					"GONE", new ExtremeTrackerService.Extreme(BigDecimal.TEN, T0, BigDecimal.ONE, T0));

			assertThat(ExtremeTrackerServiceTest.this.tracker.prune(known, Set.of(ISIN),
					Set.of("WATCHED"), Set.of())).containsOnlyKeys(ISIN);
		}

		@Test
		@DisplayName("an empty live set prunes nothing — a blip is not a liquidation")
		void emptyLiveSetPrunesNothing() {
			Map<String, ExtremeTrackerService.Extreme> known = Map.of(
					ISIN, new ExtremeTrackerService.Extreme(BigDecimal.TEN, T0, BigDecimal.ONE, T0));

			assertThat(ExtremeTrackerServiceTest.this.tracker.prune(known, Set.of(), Set.of(),
					Set.of())).hasSize(1);
		}

		@Test
		@DisplayName("empty holdings beside a full watchlist prune nothing")
		void emptyHoldingsPruneNothing() {
			// 05.11.2026: one read came back with no holdings but the watchlist intact, the shared
			// live set was not empty, and every holding's record was wiped and re-seeded.
			Map<String, ExtremeTrackerService.Extreme> known = Map.of(
					ISIN, new ExtremeTrackerService.Extreme(BigDecimal.TEN, T0, BigDecimal.ONE, T0));

			assertThat(ExtremeTrackerServiceTest.this.tracker.prune(known, Set.of(),
					Set.of("WATCHED"), Set.of())).containsOnlyKeys(ISIN);
		}

		@Test
		@DisplayName("an empty watchlist beside held positions prunes nothing")
		void emptyWatchlistPrunesNothing() {
			Map<String, ExtremeTrackerService.Extreme> known = Map.of(
					ISIN, new ExtremeTrackerService.Extreme(BigDecimal.TEN, T0, BigDecimal.ONE, T0));

			assertThat(ExtremeTrackerServiceTest.this.tracker.prune(known, Set.of("HELD"),
					Set.of(), Set.of())).containsOnlyKeys(ISIN);
		}

		@Test
		@DisplayName("an unpriced instrument keeps its record")
		void unpricedIsKept() {
			Map<String, ExtremeTrackerService.Extreme> known = Map.of(
					ISIN, new ExtremeTrackerService.Extreme(BigDecimal.TEN, T0, BigDecimal.ONE, T0));

			assertThat(ExtremeTrackerServiceTest.this.tracker.prune(known, Set.of("HELD"),
					Set.of("WATCHED"), Set.of(ISIN))).containsOnlyKeys(ISIN);
		}
	}

	@Test
	@DisplayName("a new record is never itself a reason to alert")
	void neverCausesAnAlert() {
		// The tracker returns flags for decoration only. Nothing here emits, and nothing that
		// emits consults it — otherwise a rising position would notify on every upward tick.
		ExtremeTrackerService.Outcome outcome = this.tracker.update(
				Map.of(ISIN, new ExtremeTrackerService.Extreme(new BigDecimal("100"), T0,
						new BigDecimal("100"), T0)),
				price("500"), T0, false);

		assertThat(ExtremeTrackerService.flagsFor(outcome.flags(), ISIN).any()).isTrue();
		assertThat(ExtremeTrackerService.Outcome.class.getMethods())
				.noneMatch(method -> method.getName().toLowerCase().contains("alert"));
	}
}
