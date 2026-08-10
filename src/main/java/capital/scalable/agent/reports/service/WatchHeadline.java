package capital.scalable.agent.reports.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

import capital.scalable.agent.engine.service.WatchBand;

/**
 * The journal line for a watchlist name, which has no cost basis and so can only report movement.
 *
 * <p>Reproduced from {@code signals._watch_headline} against a frozen baseline. It had been written
 * freehand — same facts, different sentence — which meant the two systems wrote different journals
 * for the same event during the parallel run, and the difference would have read as a change in
 * what the agent noticed rather than as a difference in wording.
 *
 * <p>The closing clause is the part worth keeping verbatim: saying "not held, so there is no
 * position and no P&amp;L" out loud is what stops a watchlist line being read as a holding.
 */
public final class WatchHeadline {

	private WatchHeadline() {
	}

	/**
	 * @param fallbackCurrency used when the name carries none of its own; the account's currency,
	 *     never a literal, since labelling a dollar price in euros is a wrong number rather than a
	 *     cosmetic slip
	 */
	public static String of(WatchBand.Move move, String fallbackCurrency) {
		String code = (move.currency() == null || move.currency().isBlank())
				? fallbackCurrency : move.currency();
		String direction = move.movePercent().signum() >= 0 ? "up" : "down";
		return code + " " + money(move.price()) + " — " + direction + " "
				+ percent(move.movePercent().abs()) + "% since it last had something to say, at "
				+ code + " " + money(move.anchor()) + ". Watchlist only: not held, so there is no "
				+ "position and no P&L.";
	}

	private static String money(BigDecimal value) {
		return String.format(Locale.US, "%,.2f", value);
	}

	private static String percent(BigDecimal value) {
		return String.format(Locale.US, "%.1f", value.setScale(1, RoundingMode.HALF_UP));
	}
}
