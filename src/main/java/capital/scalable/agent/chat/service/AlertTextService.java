package capital.scalable.agent.chat.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.RunEvidence;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBandService;

import org.springframework.util.StringUtils;

/**
 * What an alert may say over chat, in the shape the previous system sends.
 *
 * <p>Three lines sized for a phone banner, reproduced character for character against frozen
 * baselines: the user reads these daily, and silently restyling them is re-learning for no benefit.
 *
 * <p><b>Amounts never travel.</b> A message crosses a third party and lands on a lock screen, so an
 * alert carries the instrument, action, percentage and market price — never a euro P/L or a share
 * count. It holds no redaction flag on purpose: a boundary that can be switched off is not one.
 */
public class AlertTextService {

	/** Dropped from a remote line so it reads "SELL Canadian Solar", not "…Solar Inc". */
	private static final Set<String> NAME_NOISE = Set.of(
			"inc", "incorporated", "corp", "corporation", "co", "company", "plc", "ltd",
			"limited", "llc", "ag", "se", "nv", "n.v.", "sa", "spa", "oyj", "asa",
			"holding", "holdings", "group", "the", "ord", "adr", "class");

	private static final String SELL_EMOJI = "💰";

	private static final String BUY_EMOJI = "🩸";

	private static final String WATCH_EMOJI = "👀";

	/**
	 * The alert with the streak it fired under, when there is one.
	 *
	 * @param previousPercent the reading at the last alert, or null on a first alert — the "←" half
	 *     of line two, and what the move on line three is measured against
	 * @param high whether this is a running high, decorating line one
	 * @param low whether this is a running low
	 */
	public String forVerdict(Verdict verdict, String currency, BigDecimal previousPercent,
			boolean high, boolean low, RunEvidence evidence) {
		String text = forVerdict(verdict, currency, previousPercent, high, low);
		return Objects.isNull(evidence) ? text : text + "\n" + evidence.label();
	}

	public String forVerdict(Verdict verdict, String currency, BigDecimal previousPercent,
			boolean high, boolean low) {
		boolean buying = Action.BUY == verdict.action();
		BigDecimal threshold = buying ? verdict.buyPercent() : verdict.sellPercent();
		return compose(buying ? BUY_EMOJI : SELL_EMOJI, verdict.action().name(), verdict.name(),
				verdict.ticker(), verdict.price(), null, verdict.profitLossPercent(),
				previousPercent, null, threshold, high, low);
	}

	public String forMove(WatchBandService.Move move) {
		// Signed to the direction that fired. Both bands are configured positive — up 5, down 3 —
		// so passing the gate through unchanged would print "🎯 +3%" under a fall of three percent
		// and read as a target the price had moved away from.
		BigDecimal target = Objects.isNull(move.thresholdPercent()) ? null
				: move.movePercent().signum() >= 0
						? move.thresholdPercent().abs()
						: move.thresholdPercent().abs().negate();

		String text = compose(WATCH_EMOJI, "WATCH", move.name(), move.ticker(), move.price(),
				move.currency(), move.movePercent(), null, move.anchor(), target, false, false);
		return Objects.isNull(move.evidence()) ? text : text + "\n" + move.evidence().label();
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
		if (StringUtils.hasText(ticker)) {
			first.append(" <code>$").append(escape(ticker)).append("</code>");
		}
		if (Objects.nonNull(price)) {
			first.append(" · ").append(money(price, currency));
		}
		first.append(high ? " 🔺" : (low ? " 🔻" : ""));

		StringBuilder text = new StringBuilder(first);
		if (Objects.nonNull(value)) {
			String now = percent(value);
			text.append('\n').append(value.signum() >= 0 ? "🟢" : "🔴")
					.append(" <b>").append(now).append("</b>");
			if (Objects.nonNull(previousPrice)) {
				text.append(" ← ").append(money(previousPrice, currency));
			}
			else if (Objects.nonNull(previousPercent)) {
				text.append(" ← ").append(percent(previousPercent));
			}
		}

		// Third line: the move since the last alert, and the band that fired. The first half is
		// meaningless for a watch move — its percentage already is that move — which is why the whole
		// line used to be dropped for one. The band says why this arrived now and how far the next is.
		List<String> third = new ArrayList<>();
		if (Objects.isNull(previousPrice) && Objects.nonNull(previousPercent) && Objects.nonNull(value)
				&& value.compareTo(previousPercent) != 0) {
			BigDecimal delta = value.subtract(previousPercent);
			third.add((delta.signum() > 0 ? "↑" : "↓")
					+ delta.abs().setScale(1, RoundingMode.HALF_UP).toPlainString());
		}
		if (Objects.nonNull(threshold)) {
			// Exactly as configured, the way the evidence line already prints it. Rounded to a
			// whole percent, one alert stated its gate twice with two different numbers on the
			// fractional rungs, and the up ladder's first two rungs were indistinguishable.
			BigDecimal exact = threshold.stripTrailingZeros();
			third.add("🎯 " + (exact.signum() >= 0 ? "+" : "") + exact.toPlainString() + "%");
		}
		if (!third.isEmpty()) {
			text.append('\n').append(String.join("  ", third));
		}
		return text.toString();
	}

	/** First three meaningful words, capped — identity only, never a number. */
	static String shortName(String name) {
		if (!StringUtils.hasText(name)) {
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
		String code = !StringUtils.hasText(currency) ? "EUR"
				: currency.toUpperCase(Locale.ROOT);
		String figure = String.format(Locale.US, "%,.2f", amount);
		return "EUR".equals(code) ? "€" + figure : escape(code) + " " + figure;
	}

	private static String percent(BigDecimal value) {
		BigDecimal rounded = value.setScale(1, RoundingMode.HALF_UP);
		return (rounded.signum() >= 0 ? "+" : "") + rounded.toPlainString() + "%";
	}

	private static String escape(String raw) {
		return Objects.isNull(raw) ? ""
				: raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}
