package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.Run;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The ladder in isolation: scripted reading sequences, exact fire patterns and run states out.
 *
 * <p>Sequences here run through {@link Walker}, which threads the run and the last-fired reading
 * exactly the way a gate path does — fire moves the measuring point, silence leaves it.
 */
class RealertLadderServiceTest {

	private static final RealertLadderService.Ladders LADDERS = new RealertLadderService.Ladders(
			List.of(new BigDecimal("1.0"), new BigDecimal("0.7"), new BigDecimal("0.5")),
			List.of(new BigDecimal("0.8")),
			new BigDecimal("40"));

	private final RealertLadderService service = new RealertLadderService();

	/** Threads run + last-fired reading through a sequence, collecting the pattern. */
	private final class Walker {

		private final RealertLadderService.Ladders ladders;

		private Run run;

		private BigDecimal lastFired;

		private RealertLadderService.Decision last;

		Walker(String seeded, RealertLadderService.Ladders ladders) {
			this.lastFired = new BigDecimal(seeded);
			this.ladders = ladders;
		}

		String walk(String... readings) {
			StringBuilder pattern = new StringBuilder();
			for (String value : readings) {
				this.last = RealertLadderServiceTest.this.service.decide(
						this.run, this.lastFired, new BigDecimal(value), this.ladders);
				this.run = this.last.run();
				if (this.last.fire()) {
					this.lastFired = new BigDecimal(value);
				}
				pattern.append(this.last.fire() ? 'F' : '.');
			}
			return pattern.toString();
		}
	}

	@Nested
	@DisplayName("the rungs")
	class Rungs {

		@Test
		@DisplayName("consecutive rises face 1.0, then 0.7, then 0.5 — the spec's worked example")
		void tightening() {
			Walker walker = new Walker("5.1", LADDERS);
			assertThat(walker.walk("6.2", "6.9", "7.4", "7.7", "7.9"))
					.as("+1.1 vs 1.0, +0.7 vs 0.7, +0.5 vs 0.5, +0.3 vs 0.5, +0.5 vs 0.5")
					.isEqualTo("FFF.F");
			assertThat(walker.run).isEqualTo(
					new Run(Run.Direction.UP, 4, new BigDecimal("5.1"), new BigDecimal("7.9")));
		}

		@Test
		@DisplayName("the last rung repeats: the fifth rise still needs only 0.5")
		void lastRungRepeats() {
			Walker walker = new Walker("5.1", LADDERS);
			walker.walk("6.2", "6.9", "7.4", "7.9", "8.4", "8.9");
			assertThat(walker.last.gate()).isEqualByComparingTo("0.5");
			assertThat(walker.last.rung()).isEqualTo(2);
			assertThat(walker.run.length()).isEqualTo(6);
		}

		@Test
		@DisplayName("a reversal fire is judged by the other ladder's first rung and starts at one")
		void reversal() {
			Walker walker = new Walker("5.1", LADDERS);
			assertThat(walker.walk("6.2", "6.9", "6.1"))
					.as("two rises, then -0.8 exactly at the down gate")
					.isEqualTo("FFF");
			assertThat(walker.run).isEqualTo(
					new Run(Run.Direction.DOWN, 1, new BigDecimal("6.9"), new BigDecimal("6.1")));
		}

		@Test
		@DisplayName("a zero move neither fires nor advances, whatever the run says")
		void zeroMove() {
			Walker walker = new Walker("5.1", LADDERS);
			walker.walk("6.2", "6.2", "6.2");
			assertThat(walker.run.length()).as("only the first +1.1 fired").isEqualTo(1);
			assertThat(walker.last.rung()).isEqualTo(-1);
		}
	}

	@Nested
	@DisplayName("the retrace")
	class Retrace {

		@Test
		@DisplayName("giving back 40% of the travel ends the run silently on a non-firing cycle")
		void quietDriftBack() {
			Walker walker = new Walker("5.1", LADDERS);
			// Two fires: origin 5.1, extreme 6.9, travel 1.8. 40% given back = 0.72,
			// so 6.18 retraces — and at -0.72 from 6.9 it is under the 0.8 down gate.
			assertThat(walker.walk("6.2", "6.9", "6.18")).isEqualTo("FF.");
			assertThat(walker.run).as("run cleared, nothing announced").isNull();

			// The next qualifying move is gated by the first rung again — 1.0, not 0.5.
			assertThat(walker.walk("7.5", "7.9"))
					.as("+0.6 from 6.9 under rung-0 gate 1.0, then +1.0 exactly at it")
					.isEqualTo(".F");
			assertThat(walker.run.length()).isEqualTo(1);
		}

		@Test
		@DisplayName("the extreme is set by sub-gate readings that never fired")
		void extremeFromSubGateReading() {
			Walker walker = new Walker("5.1", LADDERS);
			// One fire at 6.2 (travel 1.1), then a sub-gate rise to 6.6 (travel 1.5, silent).
			// 40% of 1.5 is 0.6: 6.0 is 0.6 below the 6.6 extreme and must retrace — measured
			// from the last fire it is only -0.2, which no gate or lastFired-based travel sees.
			assertThat(walker.walk("6.2", "6.6", "6.0")).isEqualTo("F..");
			assertThat(walker.run).isNull();
		}

		@Test
		@DisplayName("a run below the retrace keeps its length through the wobble")
		void wobbleSurvives() {
			Walker walker = new Walker("5.1", LADDERS);
			// Travel 1.8, 40% is 0.72: giving back 0.5 keeps the run alive at length 2.
			assertThat(walker.walk("6.2", "6.9", "6.4")).isEqualTo("FF.");
			assertThat(walker.run.length()).isEqualTo(2);
		}
	}

	@Nested
	@DisplayName("one-rung ladders are the pre-ladder behaviour")
	class Degenerate {

		private final RealertLadderService.Ladders oneRung = new RealertLadderService.Ladders(
				List.of(new BigDecimal("0.7")), List.of(new BigDecimal("0.5")),
				new BigDecimal("40"));

		@Test
		@DisplayName("the gate never tightens however long the run")
		void gateIsConstant() {
			Walker walker = new Walker("12.0", this.oneRung);
			walker.walk("12.7", "13.4", "14.1", "14.8");
			assertThat(walker.last.gate()).isEqualByComparingTo("0.7");
			assertThat(walker.last.rung()).isZero();
		}

		@Test
		@DisplayName("a retrace changes nothing observable: the pattern is the scalar arithmetic's")
		void retraceIsInert() {
			Walker with = new Walker("12.0", this.oneRung);
			// Scalar arithmetic alone: +0.7 fires, +0.7 fires, -0.57 clears the 0.5 down
			// gate, +0.77 clears the 0.7 up gate. The retrace at 12.83 clears the run
			// mid-sequence and changes none of it — every rung is the same single value.
			assertThat(with.walk("12.7", "13.4", "12.83", "13.6")).isEqualTo("FFFF");
			assertThat(with.last.gate()).isEqualByComparingTo("0.7");
			assertThat(with.last.rung()).isZero();
		}
	}
}
