package capital.scalable.agent.chat.service;

import capital.scalable.agent.chat.client.TelegramMarkup;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import capital.scalable.agent.schedule.model.EarningsHit;
import capital.scalable.agent.schedule.model.EarningsReaction;

import org.springframework.util.StringUtils;

/**
 * The earnings card as it appears on a phone.
 *
 * <p>Ported from the retired system's {@code _telegram_earnings_text} rather than rewritten, and held
 * to it by frozen cases: this is a message the user has received several times a day for months, and
 * a port conveying the same facts in a different shape is a change they did not ask for.
 *
 * <p>The privacy boundary is satisfied by construction rather than by redaction. An earnings hit
 * only ever carries prices and percentages — there is no share count or position value on it to
 * omit, which is why this needs no redacted twin the way a verdict alert does.
 */
public final class EarningsTextService {

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.");

	private EarningsTextService() {
	}

	/**
	 * The status is taken from whether results are actually out, never from the calendar date.
	 *
	 * <p>A date says a report is <em>scheduled</em>; only an actual EPS figure says it happened.
	 * Reading the date as the answer is how a card announces results hours before they exist.
	 */
	public static String forHit(EarningsHit hit) {
		String who = AlertTextService.shortName(hit.name());
		if (who.isEmpty()) {
			who = Objects.isNull(hit.ticker()) ? "a holding" : hit.ticker();
		}
		String tickerPart = !StringUtils.hasText(hit.ticker()) ? ""
				: " <code>$" + TelegramMarkup.escape(hit.ticker()) + "</code>";

		String status = hit.reported() ? "✅" : "⏳";
		String verb = hit.reported() ? "Reported" : "Reports";
		String when = hit.horizon() + (hit.estimatedDate() ? " (estimated date)" : "");
		String move = Objects.isNull(hit.changePercent()) ? "last-close move unavailable"
				: "<b>" + signed(hit.changePercent()) + "%</b> last close";

		List<String> lines = new ArrayList<>();
		lines.add(status + " " + verb + " " + TelegramMarkup.escape(when) + ". " + move + ".");

		if (Objects.nonNull(hit.price()) && Objects.nonNull(hit.previousPrice())) {
			String currency = !StringUtils.hasText(hit.currency()) ? ""
					: TelegramMarkup.escape(hit.currency()) + " ";
			lines.add(currency + "<b>" + money(hit.price()) + "</b> now, " + currency
					+ "<b>" + money(hit.previousPrice()) + "</b> ("
					+ (-hit.priceLookbackDays()) + " day(s) ago)");
		}
		if (Objects.nonNull(hit.epsEstimate())) {
			String epsCurrency = !StringUtils.hasText(hit.epsCurrency()) ? ""
					: TelegramMarkup.escape(hit.epsCurrency()) + " ";
			String eps = "EPS estimate " + epsCurrency + "<b>" + signedTwo(hit.epsEstimate())
					+ "</b>";
			if (hit.reported() && Objects.nonNull(hit.epsActual())) {
				eps += ", actual " + epsCurrency + "<b>" + signedTwo(hit.epsActual()) + "</b>";
			}
			lines.add(eps);
		}
		if (Objects.nonNull(hit.portfolioPnlPercent())) {
			lines.add("Portfolio <b>" + signed(hit.portfolioPnlPercent()) + "%</b>");
		}

		// First line, immediately after the calendar mark, for the same reason the test marker sits there: a
		// notification preview truncates, and "you own this one" decides whether the card is worth opening.
		// `held` rather than a non-null percentage — a priced holding with no cost basis has a null one.
		String heldPart = hit.held() ? " ❗<b>HOLDING</b>" : "";

		return "📅" + heldPart + " <b>" + TelegramMarkup.escape(who) + "</b>" + tickerPart + "\n"
				+ String.join("\n", lines);
	}

	/**
	 * The quiet day, said out loud.
	 *
	 * <p>A digest that delivers nothing looks exactly like a digest that never ran, and the two want
	 * different responses. The candidate count is carried for that reason: it is the difference
	 * between "the calendar is empty" and "nothing was checked".
	 */
	public static String forNone(String horizon, int candidates) {
		return "📅 <b>No earnings " + TelegramMarkup.escape(horizon) + "</b>\n"
				+ candidates + " name(s) checked across your holdings and watchlist.";
	}

	/** A day with reports, none of them carded: said, or it would read as a digest that never ran. */
	public static String forSmall(String horizon, int small) {
		return "📅 <b>" + small + " name(s) report " + TelegramMarkup.escape(horizon) + "</b>\n"
				+ "Each moved less than the digest's move limit in the settings, so no card is sent.";
	}

	/**
	 * The morning block: each reaction window that closed at the last session, holdings first.
	 *
	 * <p>Changes only, never a reading of them; the report holds the rest of each row.
	 */
	public static String forReactions(List<EarningsReaction> reactions) {
		List<String> lines = new ArrayList<>();
		lines.add("📊 <b>Earnings reactions at the last close</b>");
		for (EarningsReaction reaction : reactions) {
			String who = AlertTextService.shortName(reaction.name());
			if (who.isEmpty()) {
				who = Objects.toString(reaction.ticker(), "");
			}
			String figure = Objects.isNull(reaction.percent())
					? TelegramMarkup.escape(Objects.toString(reaction.reason(), "not measured"))
					: "<b>" + signed(reaction.percent()) + "%</b>";
			lines.add((reaction.held() ? "❗" : "•") + " <b>" + TelegramMarkup.escape(who) + "</b> "
					+ reaction.days() + (reaction.days() == 1 ? " day " : " days ") + figure
					+ " · reported " + DAY.format(reaction.reportedOn()));
		}
		return String.join("\n", lines);
	}

	/**
	 * Half-up, matching {@link AlertTextService}.
	 *
	 * <p>An exact tie — 2.55 to one place — reads as 2.6 here and read as 2.5 in the renderer this came
	 * from, because Python rounded a double fractionally under the tie rather than the tie itself.
	 * Reproducing that means reproducing an artefact of binary floating point, as would {@code _EPSILON}.
	 */
	private static String signed(BigDecimal value) {
		return String.format(Locale.US, "%+.1f", value.setScale(1, RoundingMode.HALF_UP));
	}

	private static String signedTwo(BigDecimal value) {
		return String.format(Locale.US, "%+.2f", value.setScale(2, RoundingMode.HALF_UP));
	}

	private static String money(BigDecimal value) {
		return String.format(Locale.US, "%,.2f", value);
	}
}
