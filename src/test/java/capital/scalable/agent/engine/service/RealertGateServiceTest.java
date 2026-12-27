package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.TestGates;
import capital.scalable.agent.config.LadderProperties;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Verdict;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Re-alerting is what stands between a useful agent and one the user mutes.
 *
 * <p>The gate is asymmetric on purpose: a SELL climbing further is more interesting than a SELL
 * wobbling back down, so the two directions carry different thresholds.
 */
class RealertGateServiceTest {

	private static final VerdictProperties THRESHOLDS = new VerdictProperties(
			new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
			TestGates.realert("0.7", "0.5", "1.5", "3.0"));

	private final RealertGateService gate = new RealertGateService(new RealertLadderService());

	private static Verdict verdict(Action action, String profitPercent, boolean muted) {
		return new Verdict("US0378331005", "Test Co", "TST", action, muted,
				new BigDecimal("10"), new BigDecimal("110"), new BigDecimal("100"),
				new BigDecimal("1100"), new BigDecimal("100"),
				profitPercent == null ? null : new BigDecimal(profitPercent),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	private static Verdict sell(String profitPercent) {
		return verdict(Action.SELL, profitPercent, false);
	}

	private RealertGateService.Outcome run(AlertState state, Verdict... verdicts) {
		return this.gate.apply(List.of(verdicts), state, THRESHOLDS, null);
	}

	@Nested
	@DisplayName("the first run")
	class Seeding {

		@Test
		@DisplayName("a fresh state records without emitting — no wall of alerts on day one")
		void freshStateSeedsSilently() {
			RealertGateService.Outcome outcome = run(AlertState.empty(), sell("12.0"));

			assertThat(outcome.emitted()).isEmpty();
			assertThat(outcome.state().last(new AlertKey("US0378331005", AlertKey.Kind.SELL)))
					.contains(new BigDecimal("12.0"));
		}

		@Test
		@DisplayName("after seeding, the next qualifying move does alert")
		void alertsAfterSeeding() {
			AlertState state = run(AlertState.empty(), sell("12.0")).state();
			assertThat(run(state, sell("13.0")).emitted()).hasSize(1);
		}

		@Test
		@DisplayName("an instrument never seen before alerts immediately on an established state")
		void newInstrumentAlertsAtOnce() {
			AlertState state = AlertState.of(
					Map.of(new AlertKey("OTHER", AlertKey.Kind.SELL), new BigDecimal("5")));
			assertThat(run(state, sell("12.0")).emitted()).hasSize(1);
		}
	}

	@Nested
	@DisplayName("the movement gate")
	class Movement {

		private AlertState seeded() {
			return AlertState.of(Map.of(
					new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("12.0")));
		}

		@Test
		@DisplayName("a move smaller than the gate stays quiet")
		void smallMoveIsQuiet() {
			assertThat(run(seeded(), sell("12.5")).emitted()).isEmpty();
		}

		@Test
		@DisplayName("a move exactly at the gate alerts")
		void exactlyAtGateAlerts() {
			// +0.7 up is exactly the sell-up threshold — the boundary must fire, which in the
			// Python engine required an epsilon and here does not.
			assertThat(run(seeded(), sell("12.7")).emitted()).hasSize(1);
		}

		@Test
		@DisplayName("the gate differs by direction")
		void directionMatters() {
			// Down needs only 0.5, so -0.6 fires while +0.6 does not.
			assertThat(run(seeded(), sell("11.4")).emitted()).hasSize(1);
			assertThat(run(seeded(), sell("12.6")).emitted()).isEmpty();
		}

		@Test
		@DisplayName("a BUY uses the buy gates, not the sell ones")
		void buyUsesItsOwnGates() {
			AlertState state = AlertState.of(Map.of(
					new AlertKey("US0378331005", AlertKey.Kind.BUY), new BigDecimal("-12.0")));
			// Deeper dip needs 3.0: -14.0 is only 2.0 further and stays quiet.
			assertThat(RealertGateServiceTest.this.gate.apply(List.of(verdict(Action.BUY, "-14.0", false)),
					state, THRESHOLDS, null).emitted()).isEmpty();
			// Recovering needs 1.5: -10.4 is 1.6 up and fires.
			assertThat(RealertGateServiceTest.this.gate.apply(List.of(verdict(Action.BUY, "-10.4", false)),
					AlertState.of(Map.of(new AlertKey("US0378331005", AlertKey.Kind.BUY), new BigDecimal("-12.0"))),
					THRESHOLDS, null).emitted()).hasSize(1);
		}

		@Test
		@DisplayName("measurement is from the last alert, so a steady drift re-alerts repeatedly")
		void driftReAlerts() {
			AlertState state = seeded();
			int alerts = 0;
			for (String reading : List.of("12.8", "13.6", "14.4", "15.2")) {
				alerts += run(state, sell(reading)).emitted().size();
			}
			assertThat(alerts).as("each 0.8 step clears the 0.7 gate").isEqualTo(4);
		}

		@Test
		@DisplayName("oscillating around the last alert stays silent")
		void oscillationIsQuiet() {
			AlertState state = seeded();
			int alerts = 0;
			for (String reading : List.of("12.3", "11.8", "12.4", "11.9")) {
				alerts += run(state, sell(reading)).emitted().size();
			}
			assertThat(alerts).isZero();
		}
	}

	@Nested
	@DisplayName("what is never raised")
	class NeverRaised {

		@Test
		@DisplayName("a muted holding is never emitted, however far it moves")
		void mutedIsSilent() {
			AlertState state = AlertState.of(Map.of(
					new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("12.0")));
			assertThat(this.gate().apply(List.of(verdict(Action.SELL, "40.0", true)),
					state, THRESHOLDS, null).emitted()).isEmpty();
		}

		@Test
		@DisplayName("an unpriced holding has no reading to compare")
		void unpricedIsSilent() {
			assertThat(this.gate().apply(List.of(verdict(Action.SELL, null, false)),
					AlertState.of(Map.of()), THRESHOLDS, null).emitted()).isEmpty();
		}

		@Test
		@DisplayName("a HOLD is not an alert")
		void holdIsSilent() {
			assertThat(this.gate().apply(List.of(verdict(Action.HOLD, "3.0", false)),
					AlertState.of(Map.of()), THRESHOLDS, null).emitted()).isEmpty();
		}

		private RealertGateService gate() {
			return RealertGateServiceTest.this.gate;
		}
	}

	@Nested
	@DisplayName("streaks under interruptions")
	class Streaks {

		/** Two rungs up (1.0 then 0.5), so a wiped run is observable as a widened gate. */
		private static final VerdictProperties LADDERED = new VerdictProperties(
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
				new VerdictProperties.RealertProperties(
						new LadderProperties(
								List.of(new BigDecimal("1.0"), new BigDecimal("0.5")),
								List.of(new BigDecimal("1.0"))),
						new LadderProperties(
								List.of(new BigDecimal("2.0")),
								List.of(new BigDecimal("3.0"))),
						TestGates.RETRACE));

		private AlertState climbTo(String... readings) {
			AlertState state = AlertState.of(Map.of(
					new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("10.0")));
			for (String reading : readings) {
				RealertGateServiceTest.this.gate.apply(List.of(sell(reading)), state,
						LADDERED, null);
			}
			return state;
		}

		@Test
		@DisplayName("a quote outage does not wipe the streak")
		void outageKeepsTheStreak() {
			AlertState state = climbTo("11.0", "11.5");

			// The outage cycle: no quote, so the engine reports HOLD with nothing measured.
			RealertGateServiceTest.this.gate.apply(List.of(verdict(Action.HOLD, null, false)),
					state, LADDERED, null);

			// +0.5 clears the second rung only if the run of two survived the outage.
			assertThat(RealertGateServiceTest.this.gate.apply(List.of(sell("12.0")), state,
					LADDERED, null).emitted()).hasSize(1);
		}

		@Test
		@DisplayName("a priced HOLD still ends the streak")
		void holdStillEndsTheStreak() {
			AlertState state = climbTo("11.0", "11.5");

			// Standing lost on real data: back below the sell line, measured and decided.
			RealertGateServiceTest.this.gate.apply(List.of(verdict(Action.HOLD, "3.0", false)),
					state, LADDERED, null);

			// The run is gone, so +0.5 no longer clears the first rung's 1.0.
			assertThat(RealertGateServiceTest.this.gate.apply(List.of(sell("12.0")), state,
					LADDERED, null).emitted()).isEmpty();
		}
	}

	@Nested
	@DisplayName("state keys")
	class Keys {

		@Test
		@DisplayName("a SELL memory does not silence a later BUY on the same instrument")
		void actionsAreTrackedSeparately() {
			AlertState state = AlertState.of(Map.of(
					new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("12.0")));
			assertThat(RealertGateServiceTest.this.gate.apply(List.of(verdict(Action.BUY, "-15.0", false)),
					state, THRESHOLDS, null).emitted()).hasSize(1);
		}

		@Test
		@DisplayName("a SELL after a spell as a BUY alerts again, whatever the earlier SELL read")
		void theOtherSideForgetsAnOldReading() {
			AlertState state = AlertState.of(Map.of(
					new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("7.2")));
			run(state, verdict(Action.BUY, "-15.0", false));

			// 0.1 from the old SELL reading: inside every gate, so only forgetting it lets this fire.
			assertThat(run(state, sell("7.1")).emitted()).hasSize(1);
		}

		@Test
		@DisplayName("a HOLD in between forgets nothing, so hovering at the line stays quiet")
		void aHoldKeepsTheReading() {
			AlertState state = AlertState.of(Map.of(
					new AlertKey("US0378331005", AlertKey.Kind.SELL), new BigDecimal("7.2")));
			run(state, verdict(Action.HOLD, "6.9", false));

			assertThat(run(state, sell("7.1")).emitted()).isEmpty();
		}
	}
}
