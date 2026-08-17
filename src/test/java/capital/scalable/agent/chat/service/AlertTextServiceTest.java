package capital.scalable.agent.chat.service;

import java.math.BigDecimal;
import java.util.Arrays;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A Telegram message lands on a lock screen and passes through a third party. What it omits is
 * the point — and, since the format decision, what it omits no longer depends on a setting.
 *
 * <p>This class previously asserted the opposite for one case: that an unredacted alert carries
 * the euro amount and the share count. The retiring system never sent those in an alert under any
 * configuration, so the port had made an unconditional privacy property into a toggle.
 *
 * <p>The behaviour was changed to match, and this test now pins it in the direction that cannot
 * regress quietly.
 */
class AlertTextServiceTest {

	private static Verdict verdict(String pct, String abs, String qty) {
		return new Verdict("US0378331005", "Apple", "AAPL", Action.SELL, false,
				new BigDecimal(qty), new BigDecimal("292.40"), new BigDecimal("259.19"),
				new BigDecimal("3508.80"), new BigDecimal(abs), new BigDecimal(pct),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	private static String textFor(String pct, String abs, String qty) {
		return new AlertTextService().forVerdict(verdict(pct, abs, qty), "EUR", null, false, false);
	}

	@Test
	@DisplayName("an alert carries no euro P/L and no share count")
	void alertOmitsAmounts() {
		String text = textFor("12.8", "398.52", "12");

		// These two are what turn a glimpsed notification into a disclosure of position size.
		assertThat(text).doesNotContain("398.52").doesNotContain("12 shares");
	}

	@Test
	@DisplayName("and still says what happened, or it is worthless")
	void stillActionable() {
		assertThat(textFor("12.8", "398.52", "12"))
				.contains("SELL").contains("Apple").contains("+12.8%");
	}

	@Test
	@DisplayName("there is no setting that could put amounts into an alert")
	void noSettingCanReintroduceAmounts() {
		// Stated structurally rather than behaviourally. The class took a redaction flag until the
		// floor became unconditional, after which the field was assigned and never read — a setting
		// with no effect, which is its own kind of defect.
		//
		// The flag is gone, so this asserts the absence of the lever rather than one of its
		// positions.
		assertThat(AlertTextService.class.getConstructors())
				.as("a constructor argument here would be a switch on a privacy floor")
				.allSatisfy(constructor -> assertThat(constructor.getParameterCount()).isZero());
	}

	@Test
	@DisplayName("a loss keeps its sign and its colour")
	void lossKeepsSign() {
		assertThat(textFor("-12.8", "-538.50", "6")).contains("-12.8%").contains("🔴");
		assertThat(textFor("12.8", "538.50", "6")).contains("🟢");
	}

	@Test
	@DisplayName("an unpriced holding produces text without inventing a percentage")
	void noPercentWhenUnknown() {
		Verdict unpriced = new Verdict("X", "No Quote", null, Action.HOLD, false,
				new BigDecimal("1"), null, null, null, null, null,
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.NOT_EVALUATED, null);

		String text = new AlertTextService().forVerdict(unpriced, "EUR", null, false, false);

		// The target line may still appear — a threshold exists whether or not there is a reading
		// to compare against it, and the previous system prints it the same way. What must not
		// appear is a reading: no green or red dot, and no percentage standing in for one.
		assertThat(text).contains("No Quote");
		assertThat(text).doesNotContain("🟢").doesNotContain("🔴");
		assertThat(text.lines().filter(line -> line.contains("<b>+")).toList()).isEmpty();
	}

	@Test
	@DisplayName("no amount appears whatever the figures")
	void neverLeaksAnAmount() {
		for (String[] figures : new String[][] {
				{ "0.0", "0.00", "1" }, { "99.9", "123456.78", "1000" }, { "-4.2", "-9876.54", "7" } }) {
			assertThat(textFor(figures[0], figures[1], figures[2]))
					.as("figures %s", Arrays.toString(figures))
					.doesNotContain(figures[1].replace("-", ""))
					.doesNotContain(" shares");
		}
	}
}
