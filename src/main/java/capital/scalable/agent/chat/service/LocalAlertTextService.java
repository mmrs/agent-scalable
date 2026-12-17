package capital.scalable.agent.chat.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Objects;

import capital.scalable.agent.engine.model.RunEvidence;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.reports.service.AlertHeadlineService;
import capital.scalable.agent.reports.service.WatchHeadlineService;
import capital.scalable.agent.schedule.model.EarningsHit;

import org.springframework.util.StringUtils;

/**
 * The desktop banner: title and body, with nothing withheld.
 *
 * <p>The counterpart to {@link AlertTextService}. That one crosses a third party and omits euro amounts and
 * share counts; this one is drawn on the user's own screen and carries the full reading, as the local
 * journal does. Collapsing them would leak amounts to Telegram or hide them from the person alerted.
 */
public final class LocalAlertTextService {

	/**
	 * Title and body, in the order a notifier wants them, plus the key the banner is grouped by.
	 *
	 * <p>The group is per instrument and per kind, not per kind alone: keying on the kind made
	 * every SELL collapse onto a single banner, so the second holding to alert replaced the first
	 * instead of appearing beside it.
	 */
	public record Banner(String title, String body, String group, String isin) {

		public Banner(String title, String body, String group) {
			this(title, body, group, "");
		}

		public Banner(String title, String body) {
			this(title, body, "");
		}
	}

	/** "sc-agent.sell.AAPL" — stable for one instrument so a re-alert updates in place. */
	private static String group(String kind, String ticker, String name) {
		String identity = (blank(ticker) ? (Objects.isNull(name) ? "" : name) : ticker)
				.replaceAll("[^A-Za-z0-9]", "");
		if (identity.length() > 24) {
			identity = identity.substring(0, 24);
		}
		return "sc-agent." + kind + "." + (identity.isEmpty() ? "x" : identity);
	}

	private LocalAlertTextService() {
	}

	/** The banner with the streak the alert fired under appended to its body. */
	public static Banner forVerdict(Verdict verdict, String currency, BigDecimal previousPercent,
			RunEvidence evidence) {
		Banner banner = forVerdict(verdict, currency, previousPercent);
		return Objects.isNull(evidence) ? banner
				: new Banner(banner.title(), banner.body() + " " + evidence.label() + ".",
						banner.group());
	}

	public static Banner forVerdict(Verdict verdict, String currency, BigDecimal previousPercent) {
		// HOLD has no entry in the kind table and falls through to the generic pair. It cannot
		// reach here today — only SELL and BUY are announced — but leaving the switch total means a
		// future kind produces an odd-looking banner rather than an exception inside a cycle.
		String emoji = switch (verdict.action()) {
			case BUY -> "🩸";
			case SELL -> "💰";
			default -> "•";
		};
		String noun = switch (verdict.action()) {
			case BUY -> "Holding in the dip";
			case SELL -> "Holding in profit";
			default -> verdict.action().name().toLowerCase(Locale.ROOT);
		};
		String reading = Objects.isNull(verdict.profitLossPercent()) ? ""
				: signedPercent(verdict.profitLossPercent()) + "%";
		String move = movePhrase(verdict.profitLossPercent(), previousPercent);
		String lead = noun + " — " + reading + (move.isEmpty() ? "" : "  " + move);
		return new Banner(emoji + " " + verdict.action().name() + " · " + subject(verdict),
				(lead + ". " + AlertHeadlineService.of(verdict, currency)).strip(),
				group(verdict.action().name().toLowerCase(Locale.ROOT), verdict.ticker(),
						verdict.name()));
	}

	/**
	 * The browser notification: the percentage in the title, the price and the entry below.
	 *
	 * <p>It lands on lock screens, so nothing that sizes the position — no share count, no euro P/L.
	 */
	public static Banner forBrowser(Verdict verdict, String currency, BigDecimal previousPercent) {
		Banner banner = forVerdict(verdict, currency, previousPercent);
		String title = Objects.isNull(verdict.profitLossPercent()) ? banner.title()
				: banner.title() + " · " + signedPercent(verdict.profitLossPercent()) + "%";
		StringBuilder body = new StringBuilder();
		if (Objects.nonNull(verdict.price())) {
			String symbol = symbol(currency);
			body.append("Now ").append(symbol).append(money(verdict.price()));
			if (Objects.nonNull(verdict.averageCost())) {
				body.append(", Average buy ").append(symbol).append(money(verdict.averageCost()));
			}
			body.append('.');
		}
		return new Banner(title, body.toString(), banner.group(), Objects.toString(verdict.isin(), ""));
	}

	/** A watch move for the browser: the price in the title, the move and the price it left below. */
	public static Banner forBrowser(WatchBandService.Move move, String fallbackCurrency) {
		Banner banner = forMove(move, fallbackCurrency);
		String symbol = symbol(blank(move.currency()) ? fallbackCurrency : move.currency());
		String title = Objects.isNull(move.price()) ? banner.title()
				: banner.title() + " · " + symbol + money(move.price());
		String body = "Change " + signedPercent(move.movePercent()) + "%"
				+ (Objects.isNull(move.anchor()) ? "" : ", Previous " + symbol + money(move.anchor()))
				+ ".";
		return new Banner(title, body, banner.group(), Objects.toString(move.isin(), ""));
	}

	/** "€" for EUR, "$" for USD; any other code as itself and a space. */
	private static String symbol(String currency) {
		return switch (Objects.toString(currency, "")) {
			case "EUR" -> "€";
			case "USD" -> "$";
			case "GBP" -> "£";
			default -> blank(currency) ? "" : currency + " ";
		};
	}

	public static Banner forMove(WatchBandService.Move move, String currency) {
		String arrow = move.movePercent().signum() >= 0 ? "▲" : "▼";
		return new Banner("👀 WATCH " + arrow + " " + subject(move),
				"Watchlist move — " + signedPercent(move.movePercent())
						+ "% since the last alert. " + WatchHeadlineService.of(move, currency),
				group("watch", move.ticker(), move.name()));
	}

	/**
	 * The earnings card on the user's own screen.
	 *
	 * <p>Carries the same figures as the Telegram card rather than more, because an earnings hit
	 * holds nothing to withhold — no share count and no position value — so the two texts differ
	 * only in markup.
	 */
	public static Banner forEarnings(EarningsHit hit) {
		String status = hit.reported() ? "✅" : "⏳";
		String verb = hit.reported() ? "Reported" : "Reports";
		String when = hit.horizon() + (hit.estimatedDate() ? " (estimated date)" : "");
		String move = Objects.isNull(hit.changePercent()) ? "last-close move unavailable"
				: signedPercent(hit.changePercent()) + "% last close";

		StringBuilder body = new StringBuilder(status + " " + verb + " " + when + ". " + move + ".");
		if (Objects.nonNull(hit.price()) && Objects.nonNull(hit.previousPrice())) {
			String currency = blank(hit.currency()) ? "" : hit.currency() + " ";
			body.append('\n').append(currency).append(money(hit.price())).append(" now, ")
					.append(currency).append(money(hit.previousPrice())).append(" (")
					.append(-hit.priceLookbackDays()).append(" day(s) ago)");
		}
		if (Objects.nonNull(hit.epsEstimate())) {
			String epsCurrency = blank(hit.epsCurrency()) ? "" : hit.epsCurrency() + " ";
			body.append("\nEPS estimate ").append(epsCurrency)
					.append(twoDecimals(hit.epsEstimate()));
			if (hit.reported() && Objects.nonNull(hit.epsActual())) {
				body.append(", actual ").append(epsCurrency).append(twoDecimals(hit.epsActual()));
			}
		}
		if (Objects.nonNull(hit.portfolioPnlPercent())) {
			body.append("\nPortfolio ").append(signedPercent(hit.portfolioPnlPercent())).append('%');
		}
		return new Banner("📅 " + hit.subject() + " — " + verb + " " + hit.horizon() + " " + status,
				body.toString(), group("earnings", hit.ticker(), hit.name()), Objects.toString(hit.isin(), ""));
	}

	private static String money(BigDecimal value) {
		return String.format(Locale.US, "%,.2f", value);
	}

	private static String twoDecimals(BigDecimal value) {
		return String.format(Locale.US, "%+.2f", value.setScale(2, RoundingMode.HALF_UP));
	}

	private static String subject(Verdict verdict) {
		return blank(verdict.ticker()) ? verdict.name()
				: verdict.name() + " (" + verdict.ticker() + ")";
	}

	private static String subject(WatchBandService.Move move) {
		return blank(move.ticker()) ? move.name() : move.name() + " (" + move.ticker() + ")";
	}

	/**
	 * "↑ 2.3 pts (from +11.0%)" — how far the reading has come since the last alert.
	 *
	 * <p>Empty on a first alert and on no movement, so the banner never implies a change it cannot
	 * substantiate. Points, not percent: the difference between two percentages is not itself a
	 * percentage of anything.
	 */
	static String movePhrase(BigDecimal nowPercent, BigDecimal previousPercent) {
		if (Objects.isNull(nowPercent) || Objects.isNull(previousPercent)) {
			return "";
		}
		BigDecimal delta = nowPercent.subtract(previousPercent);
		if (delta.signum() == 0) {
			return "";
		}
		return (delta.signum() > 0 ? "↑ " : "↓ ") + oneDecimal(delta.abs()) + " pts (from "
				+ signedPercent(previousPercent) + "%)";
	}

	private static String signedPercent(BigDecimal value) {
		return String.format(Locale.US, "%+.1f", value.setScale(1, RoundingMode.HALF_UP));
	}

	private static String oneDecimal(BigDecimal value) {
		return String.format(Locale.US, "%.1f", value.setScale(1, RoundingMode.HALF_UP));
	}

	private static boolean blank(String text) {
		return !StringUtils.hasText(text);
	}
}
