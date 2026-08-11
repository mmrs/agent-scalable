package capital.scalable.agent.chat.service;

import java.util.Locale;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBand;

/**
 * What an alert may say over chat, in the shape the previous system sends.
 *
 * <p>Three lines sized for a phone banner: action and identity, the reading and what it was at the
 * last alert, then the move since and the level that would trigger. The format is reproduced
 * character for character from the retiring implementation, against frozen baselines — the user
 * reads these several times a day, and a migration that silently restyles their notifications is
 * a migration they have to re-learn for no benefit.
 *
 * <p>The class holds no redaction flag, and that is the point rather than an omission: it once took
 * one, and after the floor became unconditional the field was assigned and never read — a setting
 * with no effect, which is the same defect as a threshold nothing consults. {@code
 * agent.chat.redact} governs what a chat *reply* may restate, and this server composes no replies.
 *
 * <p><b>Amounts never travel.</b> Telegram messages pass through a third party and land on a lock
 * screen, so an alert carries the instrument, the action, the percentage and the market price —
 * never a euro P/L and never a share count. That is unconditional here, as it is in the system this
 * replaces: it does not depend on a redaction flag, because a setting that can be turned off is not
 * a boundary.
 */
public class AlertText {

	/** Dropped from a remote line so it reads "SELL Canadian Solar", not "…Solar Inc". */
	private static final Set<String> NAME_NOISE = Set.of(
			"inc", "incorporated", "corp", "corporation", "co", "company", "plc", "ltd",
			"limited", "llc", "ag", "se", "nv", "n.v.", "sa", "spa", "oyj", "asa",
			"holding", "holdings", "group", "the", "ord", "adr", "class");

	private static final String SELL_EMOJI = "💰";

	private static final String BUY_EMOJI = "🩸";

	private static final String WATCH_EMOJI = "👀";

	/**
	 * @param previousPercent the reading at the last alert, or null on a first alert — the "←" half
	 *     of line two, and what the move on line three is measured against
	 * @param high whether this is a running high, decorating line one
	 * @param low whether this is a running low
	 */
	public String forVerdict(Verdict verdict, String currency, BigDecimal previousPercent,
			boolean high, boolean low) {
		boolean buying = Action.BUY == verdict.action();
		BigDecimal threshold = buying ? verdict.buyPercent() : verdict.sellPercent();
		return compose(buying ? BUY_EMOJI : SELL_EMOJI, verdict.action().name(), verdict.name(),
				verdict.ticker(), verdict.price(), null, verdict.profitLossPercent(),
				previousPercent, null, threshold, high, low);
	}

	public String forMove(WatchBand.Move move) {
		// Signed to the direction that fired. Both bands are configured positive — up 5, down 3 —
		// so passing the gate through unchanged would print "🎯 +3%" under a fall of three percent
		// and read as a target the price had moved away from.
		BigDecimal target = move.thresholdPercent() == null ? null
				: move.movePercent().signum() >= 0
						? move.thresholdPercent().abs()
						: move.thresholdPercent().abs().negate();

		return compose(WATCH_EMOJI, "WATCH", move.name(), move.ticker(), move.price(),
				move.currency(), move.movePercent(), null, move.anchor(), target, false, false);
	}

	/** Direct access for the parity baselines, which drive the formatter without an engine. */
	String composeForParity(String emoji, String action, String name, String ticker,
			BigDecimal price, String currency, BigDecimal value, BigDecimal previousPercent,
			BigDecimal previousPrice, BigDecimal threshold, boolean high, boolean low) {
		return compose(emoji, action, name, ticker, price, currency, value, previousPercent,
				previousPrice, threshold, high, low);
	}

	private String compose(String emoji, String action, String name, String ticker,
			BigDecimal price, String currency, BigDecimal value, BigDecimal previousPercent,
			BigDecimal previousPrice, BigDecimal threshold, boolean high, boolean low) {

		StringBuilder first = new StringBuilder()
				.append(emoji).append(" <b>").append(escape(action)).append(' ')
				.append(escape(shortName(name))).append("</b>");
		if (ticker != null && !ticker.isBlank()) {
			first.append(" <code>$").append(escape(ticker)).append("</code>");
		}
		if (price != null) {
			first.append(" · ").append(money(price, currency));
		}
		first.append(high ? " 🔺" : (low ? " 🔻" : ""));

		StringBuilder text = new StringBuilder(first);
		if (value != null) {
			String now = percent(value);
			text.append('\n').append(value.signum() >= 0 ? "🟢" : "🔴")
					.append(" <b>").append(now).append("</b>");
			if (previousPrice != null) {
				text.append(" ← ").append(money(previousPrice, currency));
			}
			else if (previousPercent != null) {
				text.append(" ← ").append(percent(previousPercent));
			}
		}

		// Third line: the move since the last alert, and the band that fired. Only the first half
		// is meaningless for a watch move — its percentage already is that move, with nothing left
		// to diff against — and that is why the whole line used to be dropped for one. The band is
		// the part that says why this arrived now and how far the next one is.
		List<String> third = new ArrayList<>();
		if (previousPrice == null && previousPercent != null && value != null
				&& value.compareTo(previousPercent) != 0) {
			BigDecimal delta = value.subtract(previousPercent);
			third.add((delta.signum() > 0 ? "↑" : "↓")
					+ delta.abs().setScale(1, RoundingMode.HALF_UP).toPlainString());
		}
		if (threshold != null) {
			BigDecimal whole = threshold.setScale(0, RoundingMode.HALF_UP);
			third.add("🎯 " + (whole.signum() >= 0 ? "+" : "") + whole.toPlainString() + "%");
		}
		if (!third.isEmpty()) {
			text.append('\n').append(String.join("  ", third));
		}
		return text.toString();
	}

	/** First three meaningful words, capped — identity only, never a number. */
	static String shortName(String name) {
		if (name == null || name.isBlank()) {
			return "";
		}
		List<String> words = Arrays.stream(name.replace(",", " ").split("\\s+"))
				.filter(w -> !w.isBlank()).toList();
		List<String> kept = words.stream()
				.filter(w -> !NAME_NOISE.contains(strip(w).toLowerCase(Locale.ROOT)))
				.collect(Collectors.toList());
		if (kept.isEmpty()) {
			kept = words;
		}
		String joined = String.join(" ", kept.subList(0, Math.min(3, kept.size())));
		return (joined.length() > 28 ? joined.substring(0, 28) : joined).strip();
	}

	/** Python's {@code str.strip(".")} — leading and trailing dots only. */
	private static String strip(String word) {
		int start = 0;
		int end = word.length();
		while (start < end && word.charAt(start) == '.') {
			start++;
		}
		while (end > start && word.charAt(end - 1) == '.') {
			end--;
		}
		return word.substring(start, end);
	}

	/**
	 * Holdings carry no currency — they are always in the base currency — while a watchlist name
	 * keeps its own, because labelling a dollar price with a euro sign would simply be wrong.
	 */
	private static String money(BigDecimal amount, String currency) {
		String code = (currency == null || currency.isBlank()) ? "EUR"
				: currency.toUpperCase(Locale.ROOT);
		String figure = String.format(Locale.US, "%,.2f", amount);
		return "EUR".equals(code) ? "€" + figure : escape(code) + " " + figure;
	}

	private static String percent(BigDecimal value) {
		BigDecimal rounded = value.setScale(1, RoundingMode.HALF_UP);
		return (rounded.signum() >= 0 ? "+" : "") + rounded.toPlainString() + "%";
	}

	private static String escape(String raw) {
		return raw == null ? "" : raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}
