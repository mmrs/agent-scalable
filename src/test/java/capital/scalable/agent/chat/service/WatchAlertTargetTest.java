package capital.scalable.agent.chat.service;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.service.WatchBandService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The band a watch alert fired on, stated on the alert.
 *
 * <p>Written because its absence was invisible: {@code WatchBandService.Move} has carried a
 * {@code thresholdPercent} since it was built, the engine tests assert it, and the formatter
 * dropped it on the floor — so the alert never said what it had crossed.
 *
 * <p>Changing that message broke no test, which is the gap this closes rather than the bug.
 */
class WatchAlertTargetTest {

	private final AlertTextService text = new AlertTextService();

	private static WatchBandService.Move move(String price, String anchor, String movePercent,
			String threshold) {
		return new WatchBandService.Move("US1", "Palo Alto Networks", null, new BigDecimal(price),
				new BigDecimal(anchor), new BigDecimal(movePercent), new BigDecimal(threshold),
				"EUR");
	}

	@Test
	@DisplayName("a rise states the up band it crossed")
	void upBand() {
		assertThat(this.text.forMove(move("331.00", "315.20", "5.0", "5.0")))
				.contains("🎯 +5%");
	}

	@Test
	@DisplayName("a fall states the band as a fall, not as a target above the price")
	void downBandIsSigned() {
		// Both bands are configured positive — up 5, down 3 — so passing the gate through
		// unchanged printed "+3%" under a three percent fall, reading as a level the price had
		// moved away from rather than the one it had reached.
		assertThat(this.text.forMove(move("305.70", "315.20", "-3.0", "3.0")))
				.contains("🎯 -3%")
				.doesNotContain("🎯 +3%");
	}

	@Test
	@DisplayName("a fractional gate renders exactly, so both statements of it agree")
	void fractionalGateIsNotRounded() {
		// The rung-two up gate is 2.5. Rounded to a whole percent, one alert stated its gate
		// twice with two different numbers — "🎯 +3%" beside "(gate 2.5)" — and the up ladder's
		// first two rungs rendered identically, so the line could not say which was in force.
		assertThat(this.text.forMove(move("323.20", "315.20", "2.6", "2.5")))
				.contains("🎯 +2.5%")
				.doesNotContain("🎯 +3%");
		assertThat(this.text.forMove(move("309.80", "315.20", "-1.8", "1.7")))
				.contains("🎯 -1.7%");
	}

	@Test
	@DisplayName("a whole-number gate keeps its plain spelling")
	void wholeGateStaysPlain() {
		// stripTrailingZeros on 10.0 must come out "10", never "1E+1".
		assertThat(this.text.forMove(move("283.70", "315.20", "-10.0", "10.0")))
				.contains("🎯 -10%")
				.doesNotContain("E+");
	}

	@Test
	@DisplayName("the move and its anchor still read as before the band was added")
	void keepsTheMoveLine() {
		String card = this.text.forMove(move("331.00", "315.20", "5.0", "5.0"));

		assertThat(card).contains("WATCH").contains("Palo Alto");
		assertThat(card).contains("🟢").contains("+5.0%");
	}

	@Test
	@DisplayName("no band means no target line, rather than a bare marker")
	void noThreshold() {
		assertThat(this.text.forMove(new WatchBandService.Move("US1", "Palo Alto Networks", null,
				new BigDecimal("331.00"), new BigDecimal("315.20"), new BigDecimal("5.0"), null,
				"EUR"))).doesNotContain("🎯");
	}
}
