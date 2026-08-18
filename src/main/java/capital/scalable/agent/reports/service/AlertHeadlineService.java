package capital.scalable.agent.reports.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Objects;

import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.RunEvidence;
import capital.scalable.agent.engine.model.Verdict;

/**
 * The sentence an alert carries in the local journal.
 *
 * <p>Distinct from what Telegram receives, and deliberately so: a chat message crosses a third party
 * and omits the euro amount and share count, while this line is written to the user's own disk and is
 * the only place the full reading is preserved.
 *
 * <p>Reproduced from the previous system character for character against frozen baselines, because it
 * is the record a user goes back to weeks later to ask what the agent actually said.
 */
public final class AlertHeadlineService {

	private AlertHeadlineService() {
	}

	/** The headline plus the streak it fired under, when there is one. */
	public static String of(Verdict verdict, String currency, RunEvidence evidence) {
		String headline = of(verdict, currency);
		return Objects.isNull(evidence) ? headline : headline + " " + evidence.label() + ".";
	}

	public static String of(Verdict verdict, String currency) {
		if (Objects.isNull(verdict.profitLossPercent()) || Objects.isNull(verdict.profitLossAbsolute())) {
			return quantity(verdict.quantity()) + " shares at " + currency + " "
					+ money(verdict.price()) + " — no cost basis reported.";
		}

		boolean gain = verdict.profitLossAbsolute().signum() >= 0;
		String base = quantity(verdict.quantity())
				+ (isOne(verdict.quantity()) ? " share" : " shares")
				+ ", bought around " + currency + " "
				+ money(Objects.isNull(verdict.averageCost()) ? BigDecimal.ZERO : verdict.averageCost())
				+ " — now " + currency + " " + money(verdict.price()) + ", "
				+ (gain ? "up " : "down ") + percent(verdict.profitLossPercent().abs())
				+ "% (" + signedMoney(verdict.profitLossAbsolute()) + " " + currency + ").";

		if (verdict.action() == Action.SELL) {
			return base + " Past your " + trimmed(verdict.sellPercent()) + "% take-profit line.";
		}
		if (verdict.action() == Action.BUY) {
			return base + " Past your " + trimmed(verdict.buyPercent())
					+ "% dip line — could average down.";
		}
		return base;
	}

	private static boolean isOne(BigDecimal quantity) {
		return Objects.nonNull(quantity) && quantity.compareTo(BigDecimal.ONE) == 0;
	}

	/** Python's {@code %g}: no trailing zeros, no decimal point when whole. */
	private static String quantity(BigDecimal value) {
		return Objects.isNull(value) ? "0" : value.stripTrailingZeros().toPlainString();
	}

	private static String money(BigDecimal value) {
		return String.format(Locale.US, "%,.2f", value);
	}

	private static String signedMoney(BigDecimal value) {
		return String.format(Locale.US, "%+,.2f", value);
	}

	private static String percent(BigDecimal value) {
		return value.setScale(1, RoundingMode.HALF_UP).toPlainString();
	}

	/** Python's {@code %+g} on a threshold: a sign, and no pointless {@code .0}. */
	private static String trimmed(BigDecimal value) {
		BigDecimal plain = value.stripTrailingZeros();
		return (plain.signum() >= 0 ? "+" : "") + plain.toPlainString();
	}
}
