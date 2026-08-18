package capital.scalable.agent.chat.service;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Run;
import capital.scalable.agent.engine.model.RunEvidence;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.reports.service.AlertHeadlineService;
import capital.scalable.agent.reports.service.WatchHeadlineService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A laddered alert names its streak on every surface, in one shared phrase — and the phrase is
 * repetition, not conviction: it states the count and the gate, and claims nothing about what
 * happens next.
 */
class RunEvidenceTextTest {

	private static final RunEvidence THIRD_RISE = new RunEvidence(
			Run.Direction.UP, 3, 2, new BigDecimal("0.50"));

	private static Verdict sell() {
		return new Verdict("US0378331005", "Test Co", "TST", Action.SELL, false,
				new BigDecimal("10"), new BigDecimal("110"), new BigDecimal("100"),
				new BigDecimal("1100"), new BigDecimal("100"), new BigDecimal("10.0"),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	@Test
	@DisplayName("the phrase states count and gate, trailing zeros trimmed")
	void label() {
		assertThat(THIRD_RISE.label()).isEqualTo("3rd consecutive rise (gate 0.5)");
		assertThat(new RunEvidence(Run.Direction.DOWN, 21, 0, new BigDecimal("3.0")).label())
				.isEqualTo("21st consecutive fall (gate 3)");
		assertThat(new RunEvidence(Run.Direction.DOWN, 12, 0, BigDecimal.ONE).label())
				.isEqualTo("12th consecutive fall (gate 1)");
	}

	@Test
	@DisplayName("the journal headline carries the streak, and without one is unchanged")
	void headline() {
		String plain = AlertHeadlineService.of(sell(), "EUR");
		assertThat(AlertHeadlineService.of(sell(), "EUR", THIRD_RISE))
				.isEqualTo(plain + " 3rd consecutive rise (gate 0.5).");
		assertThat(AlertHeadlineService.of(sell(), "EUR", null)).isEqualTo(plain);
	}

	@Test
	@DisplayName("banner and chat text append the same phrase")
	void bannerAndChat() {
		LocalAlertTextService.Banner plain =
				LocalAlertTextService.forVerdict(sell(), "EUR", null);
		assertThat(LocalAlertTextService.forVerdict(sell(), "EUR", null, THIRD_RISE).body())
				.isEqualTo(plain.body() + " 3rd consecutive rise (gate 0.5).");

		AlertTextService text = new AlertTextService();
		assertThat(text.forVerdict(sell(), "EUR", null, false, false, THIRD_RISE))
				.isEqualTo(text.forVerdict(sell(), "EUR", null, false, false)
						+ "\n3rd consecutive rise (gate 0.5)");
	}

	@Test
	@DisplayName("a watch move carries its streak into headline and chat")
	void watchMove() {
		WatchBandService.Move move = new WatchBandService.Move("US1", "Tesla", "TSLA",
				new BigDecimal("105"), new BigDecimal("100"), new BigDecimal("5.0"),
				new BigDecimal("5.0"), "EUR",
				new RunEvidence(Run.Direction.UP, 2, 1, new BigDecimal("5.0")));
		assertThat(WatchHeadlineService.withEvidence(move, "EUR"))
				.endsWith(" 2nd consecutive rise (gate 5).");
	}
}
