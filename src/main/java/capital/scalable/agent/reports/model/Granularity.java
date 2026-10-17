package capital.scalable.agent.reports.model;

import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.util.Locale;

/**
 * How periods are grouped.
 *
 * <p>All four exist because each hides the one below it: a year hides a bad quarter inside a
 * good one, and a month hides the single day that made it.
 */
public enum Granularity {
	DAY("Daily", "Day"),
	WEEK("Weekly", "Week"),
	MONTH("Monthly", "Month"),
	YEAR("Yearly", "Year");

	private final String label;

	private final String heading;

	Granularity(String label, String heading) {
		this.label = label;
		this.heading = heading;
	}

	/** The identifier the page uses — element ids, {@code data-grain}, the series map. */
	public String key() {
		return name().toLowerCase(Locale.ROOT);
	}

	/** What the switch is labelled. */
	public String label() {
		return this.label;
	}

	/** What the period column is headed once this grouping is showing. */
	public String heading() {
		return this.heading;
	}

	/** Public so a caller can ask whether two dates fall in the same period, one definition. */
	public static String keyFor(LocalDate when, Granularity granularity) {
		// Zero-padded, because these keys are sorted as text: "2026-9" would sort after
		// "2026-10" and put the running total out of order without anything looking wrong.
		return switch (granularity) {
			case YEAR -> String.valueOf(when.getYear());
			case MONTH -> "%04d-%02d".formatted(when.getYear(), when.getMonthValue());
			// ISO week, with ISO's own week-based year: the days around New Year belong to a week
			// that can sit in the adjacent year, and pairing an ISO week number with the calendar
			// year would file 29 December 2025 under 2025-W01 — a week that runs in 2026.
			case WEEK -> "%04d-W%02d".formatted(
					when.get(IsoFields.WEEK_BASED_YEAR),
					when.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
			case DAY -> when.toString();
		};
	}

	/**
	 * The rules that make a page's grouping switch work without script: the sibling combinator,
	 * and unquoted keys, because a {@code <style>} element is raw text and a quote arrives escaped.
	 */
	public static String switchCss() {
		StringBuilder css = new StringBuilder();
		for (Granularity granularity : values()) {
			String key = granularity.key();
			css.append("#grain-").append(key).append(":checked~.periodhead label[for=grain-")
					.append(key).append("]{color:var(--accent);border-color:var(--accent)}\n");
			css.append("html:not(.js) #grain-").append(key).append(":checked~[data-grain=")
					.append(key).append("]{display:block}\n");
		}
		return css.toString();
	}
}
