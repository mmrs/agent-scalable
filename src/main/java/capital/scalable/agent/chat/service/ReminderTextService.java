package capital.scalable.agent.chat.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.portfolio.model.ObservedRange;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.model.WindowChange;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderCard;

import org.springframework.util.StringUtils;

/**
 * A reminder as it appears on a phone.
 *
 * <p>Everything the card must admit about itself is said here rather than left to the reader: that
 * it is late, that it is the last one, that the reporting date moved.
 *
 * <p>The user's text is reproduced as written and attributed to the day they wrote it. It is never
 * rewritten, summarised or folded into a suggestion.
 *
 * <p>Figures go in a {@code <pre>} block. Proportional text cannot align windows whose labels are
 * two, three and four characters wide, and a ragged column reads worse than no column.
 */
public final class ReminderTextService {

	/** Wide enough for "365d" and "YTD" both. */
	private static final int LABEL_WIDTH = 6;

	private static final int CHANGE_WIDTH = 8;

	private ReminderTextService() {
	}

	/**
	 * @param latest the newest stored bar, which is where the price comes from — no broker call,
	 *     so the figure is named as observed on its own day rather than implied to be live
	 */
	public static String forCard(ReminderCard card, String name, String ticker, PriceBar latest,
			List<WindowChange> changes, Map<String, ObservedRange> ranges, String currency,
			ZoneId localZone) {
		List<String> lines = new ArrayList<>();
		lines.add(headline(card, name, ticker));
		if (card.wasMoved()) {
			lines.add("↪️ Moved from " + card.movedFrom() + ".");
		}
		if (card.late()) {
			lines.add("⏰ Late — owed earlier, and the agent could not send it then.");
		}

		headlineMove(changes).ifPresent(lines::add);

		lines.add("");
		lines.add("<b>Note</b> · " + recorded(card, localZone));
		lines.add("<b>" + escape(card.reminder().text()) + "</b>");

		if (Objects.nonNull(latest)) {
			lines.add("");
			lines.addAll(figures(latest, changes, ranges, currency));
		}
		lines.add("");
		lines.add(standing(card));
		return String.join("\n", lines);
	}

	/**
	 * Only an earnings anchor may say "reports".
	 *
	 * <p>A reminder on a date the user named has nothing to do with a reporting date, and may name
	 * no instrument at all — announcing that it reports invents an event.
	 */
	private static String headline(ReminderCard card, String name, String ticker) {
		String tickerPart = !StringUtils.hasText(ticker) ? ""
				: " <code>$" + escape(ticker) + "</code>";
		if (card.reminder().anchor() == AnchorKind.AT) {
			return StringUtils.hasText(name)
					? "📌 <b>" + escape(name) + "</b>" + tickerPart + " · " + card.event()
					: "📌 <b>Reminder</b> · " + card.event();
		}
		String who = StringUtils.hasText(name) ? escape(name) : "This instrument";
		return "📌 <b>" + who + "</b>" + tickerPart + " reports " + card.event();
	}

	/**
	 * The shortest window, given the colour the verdict alerts give their own headline figure.
	 *
	 * <p>Outside the aligned block deliberately: an emoji is not one monospace cell wide, so a
	 * coloured column would be the one thing that does not line up.
	 */
	private static Optional<String> headlineMove(List<WindowChange> changes) {
		return changes.stream()
				.filter(WindowChange::available)
				.findFirst()
				.map(first -> (first.percent().signum() >= 0 ? "🟢" : "🔴")
						+ " <b>" + signed(first.percent()) + "%</b> "
						+ escape(first.window().label()));
	}

	private static String recorded(ReminderCard card, ZoneId localZone) {
		return Objects.isNull(card.reminder().createdAt()) ? "when you wrote it"
				: LocalDate.ofInstant(card.reminder().createdAt(), localZone).toString();
	}

	/**
	 * One aligned block, with the reasons collected underneath it.
	 *
	 * <p>A window that cannot be backed still appears — omitting it would leave the card shorter
	 * and apparently complete.
	 *
	 * <p>But its reason is said once for every window that shares it, rather than repeated on each
	 * row, where four identical clauses drowned the figures they sat beside.
	 */
	private static List<String> figures(PriceBar latest, List<WindowChange> changes,
			Map<String, ObservedRange> ranges, String currency) {
		List<String> lines = new ArrayList<>();
		// "Snapshot" rather than "Price": the figure is the newest stored bar, not a live quote,
		// and the heading is the cheapest place to say so.
		lines.add("<b>Price snapshot</b> · observed " + latest.date());
		lines.add(escape(currency) + " <b>" + money(latest.close()) + "</b>");

		StringBuilder block = new StringBuilder();

		// A window the store cannot back at all is left out rather than shown as two dashes over
		// a line of boilerplate. Until capture accumulates that boilerplate is identical on every
		// card and longer than the figures it explains.
		for (WindowChange change : changes) {
			ObservedRange found = ranges.get(change.window().extremesKey());
			boolean hasRange = Objects.nonNull(found) && found.available();
			if (!change.available() && !hasRange) {
				continue;
			}
			block.append(pad(change.window().label(), LABEL_WIDTH))
					.append(lead(change.available() ? signed(change.percent()) + "%" : "—",
							CHANGE_WIDTH));
			if (hasRange) {
				// Hyphenated and unspaced: spaced, the separator was indistinguishable from the
				// em dash standing for "nothing here" one row below it.
				block.append("   ").append(money(found.low())).append('-')
						.append(money(found.high()));
			}
			block.append('\n');
		}

		String rows = block.toString().stripTrailing();
		if (!rows.isEmpty()) {
			lines.add("<pre>" + escape(rows) + "</pre>");
		}
		return lines;
	}

	/**
	 * What the user is owed after this one.
	 *
	 * <p>The last card says it is the last. A series that simply stops arriving cannot be told
	 * apart from one that broke, and the reader would have no reason to look.
	 */
	private static String standing(ReminderCard card) {
		if (card.reminder().isUnbounded()) {
			return "<i>Repeats at every report until you stop it.</i>";
		}
		if (card.reminder().limit() == 1) {
			// "The last of 1" reads as a riddle, and it was the commonest case.
			return "<i>One-off — nothing further.</i>";
		}
		if (card.finalDelivery()) {
			return "<i>Last of " + card.reminder().limit() + " — nothing further.</i>";
		}
		return "<i>" + card.deliveryNumber() + " of " + card.reminder().limit()
				+ " — more to come.</i>";
	}

	/** Left-aligned in a fixed column, so labels line up whatever their width. */
	private static String pad(String text, int width) {
		return text.length() >= width ? text + " " : text + " ".repeat(width - text.length());
	}

	/** Right-aligned, so signs and decimal points line up down the column. */
	private static String lead(String text, int width) {
		return text.length() >= width ? text : " ".repeat(width - text.length()) + text;
	}

	private static String money(BigDecimal value) {
		return Objects.isNull(value) ? "—"
				: value.setScale(2, RoundingMode.HALF_UP).toPlainString();
	}

	private static String signed(BigDecimal value) {
		if (Objects.isNull(value)) {
			return "—";
		}
		BigDecimal rounded = value.setScale(2, RoundingMode.HALF_UP);
		return (rounded.signum() >= 0 ? "+" : "") + rounded.toPlainString();
	}

	/** The three characters Telegram's HTML parser treats as markup. */
	private static String escape(String text) {
		return Objects.isNull(text) ? ""
				: text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}
