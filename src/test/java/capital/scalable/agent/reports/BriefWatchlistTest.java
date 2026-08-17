package capital.scalable.agent.reports;

import java.util.Locale;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.reports.model.ReportFindings;
import capital.scalable.agent.reports.model.PortfolioReport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The brief lists what is watched as well as what is held.
 *
 * <p>The port had dropped the section entirely — not a layout difference but a capability
 * disappearing, since a watched name exists precisely because the user asked to be told about it.
 *
 * <p>Nothing would have reported its absence: the parity baselines cover verdicts, not what a
 * brief renders, and the capability inventory counts tools.
 */
class BriefWatchlistTest {

	private static WatchItem watched(String name, String price, String previousClose) {
		return new WatchItem("US-" + name, name, name.substring(0, 3).toUpperCase(Locale.ROOT),
				new BigDecimal(price), "EUR", false,
				previousClose == null ? null : new BigDecimal(previousClose));
	}

	private static PortfolioReport reportWith(WatchItem... watchlist) {
		return new PortfolioReport(LocalDate.of(2026, 8, 9), "EUR", SessionMode.READ_ONLY,
				"MONITOR", new BigDecimal("1000"), new BigDecimal("10"), new BigDecimal("100"),
				new BigDecimal("11.1"), List.of(), List.of(), List.of(),
				ReportFindings.none(), true, LocalTime.NOON, 4, null, null, List.of(watchlist));
	}

	@Test
	@DisplayName("watched names are ordered by the day's move, weakest first")
	void orderedByDayChange() {
		PortfolioReport report = reportWith(
				watched("Alpha", "110", "100"),     // +10%
				watched("Bravo", "90", "100"),      // -10%
				watched("Delta", "102", "100"));    // +2%

		assertThat(report.watchlistByDayChange()).extracting(WatchItem::name)
				.containsExactly("Bravo", "Delta", "Alpha");
	}

	@Test
	@DisplayName("a name with no reported move sorts last, not as though it were flat")
	void unknownSortsLast() {
		// Treating null as zero would bury a real faller beneath a name nobody has a figure for,
		// which is the failure that makes an ordered list worse than an unordered one.
		PortfolioReport report = reportWith(
				watched("Alpha", "110", "100"),     // +10%
				watched("Quiet", "50", null),       // unknown
				watched("Bravo", "90", "100"));     // -10%

		assertThat(report.watchlistByDayChange()).extracting(WatchItem::name)
				.containsExactly("Bravo", "Alpha", "Quiet");
	}

	@Test
	@DisplayName("an empty watchlist produces no section rather than an empty table")
	void emptyWatchlistIsNotRendered() {
		assertThat(reportWith().hasWatchlist()).isFalse();
	}

}
