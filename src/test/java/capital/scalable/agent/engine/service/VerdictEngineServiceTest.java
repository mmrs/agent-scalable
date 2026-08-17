package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Verdict;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A bug here produces a wrong suggestion about real money, which is why the Python suite says the
 * same thing about its own copy of these rules.
 */
class VerdictEngineServiceTest {

	private static final VerdictProperties THRESHOLDS = new VerdictProperties(
			new BigDecimal("10.0"),   // sell at +10%
			new BigDecimal("-10.0"),  // buy at -10%
			null,                     // no absolute floor unless a test sets one
			new BigDecimal("0.7"), new BigDecimal("0.5"),
			new BigDecimal("1.5"), new BigDecimal("3.0"));

	private final VerdictEngineService engine = new VerdictEngineService();

	private static Holding holding(String price, String averageCost) {
		return new Holding("US0378331005", "Test Co", "TST", new BigDecimal("10"),
				price == null ? null : new BigDecimal(price),
				averageCost == null ? null : new BigDecimal(averageCost), "EUR");
	}

	private Verdict judge(String price, String averageCost) {
		return this.engine.evaluate(holding(price, averageCost), THRESHOLDS, false, null);
	}

	@Nested
	@DisplayName("the threshold boundary")
	class Boundary {

		@Test
		@DisplayName("exactly +10% fires SELL — the case the Python epsilon exists to rescue")
		void exactlyAtSellThresholdFires() {
			// 100.00 → 110.00 computes as 9.999999999999998% in IEEE-754. BigDecimal makes it
			// exactly 10, so no epsilon is needed and none is present (design D8).
			Verdict verdict = judge("110.00", "100.00");
			assertThat(verdict.profitLossPercent()).isEqualByComparingTo("10");
			assertThat(verdict.action()).isEqualTo(Action.SELL);
		}

		@Test
		@DisplayName("exactly -10% fires BUY")
		void exactlyAtBuyThresholdFires() {
			assertThat(judge("90.00", "100.00").action()).isEqualTo(Action.BUY);
		}

		@Test
		@DisplayName("a hair below the sell line holds")
		void justBelowSellHolds() {
			assertThat(judge("109.99", "100.00").action()).isEqualTo(Action.HOLD);
		}

		@Test
		@DisplayName("a hair above the buy line holds")
		void justAboveBuyHolds() {
			assertThat(judge("90.01", "100.00").action()).isEqualTo(Action.HOLD);
		}
	}

	@Nested
	@DisplayName("absent figures")
	class Absent {

		@Test
		@DisplayName("no quote means reported, not judged")
		void noPriceIsNotEvaluated() {
			Verdict verdict = judge(null, "100.00");
			assertThat(verdict.action()).isEqualTo(Action.HOLD);
			assertThat(verdict.evaluated()).isFalse();
			assertThat(verdict.profitLossPercent()).isNull();
			assertThat(verdict.toward()).isEqualTo(Verdict.Toward.NOT_EVALUATED);
		}

		@Test
		@DisplayName("no cost basis yields null rather than zero")
		void noAverageCostIsNull() {
			Verdict verdict = judge("110.00", null);
			assertThat(verdict.profitLossPercent()).isNull();
			assertThat(verdict.profitLossAbsolute()).isNull();
			assertThat(verdict.sellAt()).isNull();
		}

		@Test
		@DisplayName("a zero cost basis yields null, not an infinite return")
		void zeroCostBasisIsNull() {
			assertThat(judge("110.00", "0").profitLossPercent()).isNull();
		}
	}

	@Nested
	@DisplayName("suppression")
	class Suppression {

		@Test
		@DisplayName("a muted holding keeps its verdict but never alerts")
		void mutedKeepsVerdict() {
			Verdict verdict = VerdictEngineServiceTest.this.engine
					.evaluate(holding("120.00", "100.00"), THRESHOLDS, true, "muted in agent.toml");
			assertThat(verdict.action()).isEqualTo(Action.SELL);
			assertThat(verdict.muted()).isTrue();
			assertThat(verdict.actionable()).isFalse();
			assertThat(verdict.note()).isEqualTo("muted in agent.toml");
		}

		@Test
		@DisplayName("an unmuted SELL is actionable")
		void unmutedIsActionable() {
			assertThat(judge("120.00", "100.00").actionable()).isTrue();
		}
	}

	@Nested
	@DisplayName("the absolute floor")
	class Floor {

		private Verdict withFloor(String price, String floor) {
			VerdictProperties withMinimum = new VerdictProperties(
					THRESHOLDS.sellProfitPct(), THRESHOLDS.buyDipPct(), new BigDecimal(floor),
					THRESHOLDS.sellRealertUpPct(), THRESHOLDS.sellRealertDownPct(),
					THRESHOLDS.buyRealertUpPct(), THRESHOLDS.buyRealertDownPct());
			return VerdictEngineServiceTest.this.engine
					.evaluate(holding(price, "100.00"), withMinimum, false, null);
		}

		@Test
		@DisplayName("a gain below the floor does not become a SELL")
		void trivialGainIsHeld() {
			// +20% of 10 shares = 200 absolute, below a 500 floor.
			assertThat(withFloor("120.00", "500").action()).isEqualTo(Action.HOLD);
		}

		@Test
		@DisplayName("a gain clearing the floor becomes a SELL")
		void realGainSells() {
			assertThat(withFloor("120.00", "100").action()).isEqualTo(Action.SELL);
		}

		@Test
		@DisplayName("the floor never blocks a BUY — it is a take-profit guard only")
		void floorDoesNotBlockBuy() {
			assertThat(withFloor("80.00", "100000").action()).isEqualTo(Action.BUY);
		}
	}

	@Nested
	@DisplayName("distance and trigger prices")
	class Distance {

		@Test
		@DisplayName("past the sell line, distance measures how far past")
		void distancePastSell() {
			Verdict verdict = judge("125.00", "100.00");
			assertThat(verdict.distancePercent()).isEqualByComparingTo("15");
			assertThat(verdict.toward()).isEqualTo(Verdict.Toward.PAST_SELL_LEVEL);
		}

		@Test
		@DisplayName("holding, distance names the nearer line")
		void distanceNamesNearerLine() {
			assertThat(judge("108.00", "100.00").toward()).isEqualTo(Verdict.Toward.GAIN_FROM_SELL);
			assertThat(judge("95.00", "100.00").toward()).isEqualTo(Verdict.Toward.DROP_FROM_BUY);
		}

		@Test
		@DisplayName("distance while holding is always positive")
		void holdDistanceIsPositive() {
			for (String price : List.of("91.00", "95.00", "100.00", "105.00", "109.00")) {
				assertThat(judge(price, "100.00").distancePercent())
						.as("price %s", price).isGreaterThanOrEqualTo(BigDecimal.ZERO);
			}
		}

		@Test
		@DisplayName("trigger prices are exact, not approximated")
		void triggerPricesAreExact() {
			Verdict verdict = judge("105.00", "100.00");
			assertThat(verdict.sellAt()).isEqualByComparingTo("110");
			assertThat(verdict.buyAt()).isEqualByComparingTo("90");
		}
	}

	@Nested
	@DisplayName("ranking")
	class Ranking {

		@Test
		@DisplayName("SELL before BUY before HOLD, larger money first within each")
		void mostConsequentialFirst() {
			List<Verdict> ranked = VerdictEngineServiceTest.this.engine.rank(List.of(
					VerdictEngineServiceTest.this.judge("100.00", "100.00"),   // HOLD
					VerdictEngineServiceTest.this.judge("80.00", "100.00"),    // BUY, 200 down
					VerdictEngineServiceTest.this.judge("120.00", "100.00"),   // SELL, 200 up
					VerdictEngineServiceTest.this.judge("200.00", "100.00"))); // SELL, 1000 up

			assertThat(ranked).extracting(Verdict::action)
					.containsExactly(Action.SELL, Action.SELL, Action.BUY, Action.HOLD);
			assertThat(ranked.get(0).profitLossAbsolute()).isEqualByComparingTo("1000");
		}
	}
}
