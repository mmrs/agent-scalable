package capital.scalable.agent.reports.model;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

import capital.scalable.agent.market.model.ReportTime;

/**
 * One upcoming reporting date, as the portfolio and market briefs both list it.
 *
 * <p>One type for both so the two lists cannot drift apart; they render through the same fragment.
 *
 * @param held false for a watched name; null when the sweep's record does not say which is which
 */
public record UpcomingEarnings(String isin, String name, LocalDate date, ReportTime time,
		Boolean held) {

	/** Tagged only when known to be watched — an unknown is not presented as either. */
	public boolean watched() {
		return Boolean.FALSE.equals(this.held);
	}

	/** Empty when the time is not known, so the row does not shout "unknown" at every name. */
	public String timeLabel() {
		return switch (this.time) {
			case BEFORE_OPEN -> "before open";
			case DURING_MARKET -> "during market";
			case AFTER_CLOSE -> "after close";
			case UNKNOWN -> "";
		};
	}

	/** Soonest first, holdings ahead of watched names on the same day, then by name. */
	public static List<UpcomingEarnings> soonestFirst(Collection<UpcomingEarnings> rows) {
		return rows.stream()
				.sorted(Comparator.comparing(UpcomingEarnings::date)
						.thenComparing(UpcomingEarnings::watched)
						.thenComparing(UpcomingEarnings::name,
								Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
				.toList();
	}
}
