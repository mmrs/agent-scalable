package capital.scalable.agent.reports;

import java.util.Locale;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.reports.model.ReportFindings;
import capital.scalable.agent.portfolio.model.PriceWindow;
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

	/** These tests are about other parts of the brief; the columns only need to exist. */
	private static final List<PriceWindow> WINDOWS = PriceWindow.from(List.of(1, 7));

	private static final List<String> DEFAULTS = List.of("D1", "D7");

	private static WatchItem watched(String name, String price, String previousClose) {
		return new WatchItem("US-" + name, name, name.substring(0, 3).toUpperCase(Locale.ROOT),
				new BigDecimal(price), "EUR", false,
				previousClose == null ? null : new BigDecimal(previousClose));
	}

	private static PortfolioReport reportWith(WatchItem... watchlist) {
		return new PortfolioReport(LocalDate.of(2026, 8, 9), "EUR", SessionMode.READ_ONLY,
				"MONITOR", new BigDecimal("1000"), new BigDecimal("10"), new BigDecimal("100"),
				new BigDecimal("11.1"), List.of(), List.of(), List.of(),
				ReportFindings.none(), true, LocalTime.NOON, 4, null, null, List.of(watchlist), Map.of(), WINDOWS, DEFAULTS);
	}

	@Test
	@DisplayName("watched names are ordered alphabetically")
	void orderedByName() {
		// A watched name has no position, so no figure ranks it — the reason to look one up is
		// that you already know which one you want.
		PortfolioReport report = reportWith(
				watched("Delta", "102", "100"),
				watched("Alpha", "110", "100"),
				watched("Bravo", "90", "100"));

		assertThat(report.watchlistByName()).extracting(WatchItem::name)
				.containsExactly("Alpha", "Bravo", "Delta");
	}

	@Test
	@DisplayName("the order is the server's, so a viewer that runs no script still gets it")
	void orderingDoesNotDependOnTheScript() {
		// The brief is mostly read as an attachment, where no script runs. An order imposed on
		// load is one only a laptop ever sees, which is how the two came to disagree.
		PortfolioReport report = reportWith(
				watched("zeta", "102", "100"),
				watched("Alpha", "110", "100"),
				watched("Quiet", "50", null));

		assertThat(report.watchlistByName()).extracting(WatchItem::name)
				.as("case is not a reason to sort a name to the end")
				.containsExactly("Alpha", "Quiet", "zeta");
	}

	@Test
	@DisplayName("an empty watchlist produces no section rather than an empty table")
	void emptyWatchlistIsNotRendered() {
		assertThat(reportWith().hasWatchlist()).isFalse();
	}

}
