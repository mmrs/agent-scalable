package capital.scalable.agent.portfolio.model;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A span a price change is measured over.
 *
 * <p>Configured rather than enumerated. The windows a reader wants are a preference, not a
 * property of the system: {@code agent.prices.change-windows} names them in days, in the order the
 * columns appear, and adding one is a configuration change rather than a code change.
 *
 * <p>Year-to-date is the exception and is why this is not simply an integer. It measures from the
 * last close of the previous year, which no number of days expresses — 365 days is a rolling year,
 * a different figure in every month but January.
 *
 * @param key how the column is addressed in the rendered page; safe for an HTML attribute
 * @param days null for year-to-date, which has no fixed length
 */
public record PriceWindow(String key, String label, Integer days) {

	/** Measured from the last close of the previous calendar year. */
	public static final PriceWindow YEAR_TO_DATE = new PriceWindow("YTD", "YTD", null);

	public PriceWindow {
		Objects.requireNonNull(key, "a window needs a key");
		Objects.requireNonNull(label, "a window needs a label");
	}

	public static PriceWindow ofDays(int days) {
		return new PriceWindow("D" + days, days + "d", days);
	}

	/** The configured day windows, in order, with year-to-date last. */
	public static List<PriceWindow> from(List<Integer> days) {
		List<PriceWindow> windows = new ArrayList<>(
				days.stream().distinct().map(PriceWindow::ofDays).toList());
		windows.add(YEAR_TO_DATE);
		return List.copyOf(windows);
	}

	/**
	 * The key of this window's observed high/low column.
	 *
	 * <p>The same span answering a second question: the change column says how far it moved, this
	 * says what range it moved within. One configured list drives both, so a window cannot exist
	 * for one and not the other.
	 */
	public String extremesKey() {
		return "X" + this.key;
	}

	/** What the range column is called — the window's own label, said as a range. */
	public String extremesLabel() {
		return this.label + " range";
	}

	public boolean isYearToDate() {
		return Objects.isNull(this.days);
	}

	/**
	 * The day this window's baseline is sought at or before.
	 *
	 * <p>At or before, not on: a target landing on a weekend, a holiday or a day the agent was down
	 * resolves to the most recent day actually recorded, and the report names which day that was.
	 */
	public LocalDate baselineTarget(LocalDate today) {
		return isYearToDate()
				? today.withDayOfYear(1).minusDays(1)
				: today.minusDays(this.days);
	}
}
