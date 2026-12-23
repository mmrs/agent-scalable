package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.portfolio.model.ObservedRange;
import capital.scalable.agent.portfolio.model.PriceExtremes;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.reports.model.InstrumentPrices;
import capital.scalable.agent.reports.model.PortfolioReport;
import capital.scalable.agent.reports.model.ReportFindings;
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The observed range must render its figures, not merely its markup.
 *
 * <p>Every range cell of the live brief read as a dash for the two days capture had been running:
 * the store held the bars and the view computed the extremes, but the page looked them up under
 * the change column's key while they are filed under the range column's.
 *
 * <p>The tests that existed asserted the span, the toggle and the CSS — all of which were
 * correct — so nothing failed.
 */
@DisplayName("the brief's observed range renders the figures it holds")
class BriefObservedRangeTest extends BaseIT {

	@Autowired
	private ReportDocumentService documents;

	private static final List<PriceWindow> WINDOWS = PriceWindow.from(List.of(1, 7));

	private static final PriceWindow ONE_DAY = WINDOWS.getFirst();

	private static final PriceWindow WEEK = WINDOWS.get(1);

	private static final PriceWindow YEAR_TO_DATE = WINDOWS.getLast();

	/**
	 * A day's range for the watched name, filed as the view files it.
	 *
	 * <p>Every window carries an entry, as the view leaves them. Omitting one would let the
	 * template's own null branch answer for it, and an assertion on a reason string would pass
	 * without the reason ever having been rendered from an {@link ObservedRange}.
	 */
	private static PortfolioReport report() {
		return reportOf(new InstrumentPrices(List.of(), null,
				Map.of(ONE_DAY.extremesKey(), ObservedRange.of(new PriceExtremes(
								new BigDecimal("44.80"), LocalDate.of(2026, 8, 25),
								new BigDecimal("41.15"), LocalDate.of(2026, 8, 25))),
						WEEK.extremesKey(), ObservedRange.unavailable(
								ObservedRange.Unavailable.SUSPECTED_SPLIT),
						YEAR_TO_DATE.extremesKey(), ObservedRange.unavailable(
								ObservedRange.Unavailable.NOT_ENOUGH_HISTORY))));
	}

	/** The one watched name, carrying whatever the price store had to say about it. */
	private static PortfolioReport reportOf(InstrumentPrices prices) {
		return new PortfolioReport(LocalDate.of(2026, 8, 25), "EUR", SessionMode.READ_ONLY,
				"MONITOR", new BigDecimal("1000"), new BigDecimal("100"),
				new BigDecimal("50"), new BigDecimal("5"),
				List.of(), List.of(), List.of(), ReportFindings.none(), true,
				LocalTime.NOON, 5, null, null,
				List.of(new WatchItem("US9", "Delta Inc", "DLT",
						new BigDecimal("42.10"), "EUR", false)),
				Map.of("US9", prices), WINDOWS, List.of("D1", "D7"));
	}

	@Test
	@DisplayName("a stored day range appears as its low and high, not as a dash")
	void theDayRangeIsRendered() {
		String text = ReportText.of(this.documents.of(report()));

		assertThat(text)
				.as("the figures the view computed must reach the page")
				.contains("41.15")
				.contains("44.80");
	}

	@Test
	@DisplayName("the range carries the days its extremes fell on")
	void theRangeNamesItsDays() {
		// The tooltip is the whole answer to "when": a range without its dates cannot be read
		// against anything.
		assertThat(ReportText.of(this.documents.of(report())))
				.contains("low 2026-08-25, high 2026-08-25");
	}

	@Test
	@DisplayName("a window with no range says why, rather than going quietly blank")
	void anAbsentRangeStatesItsReason() {
		// The two refusals must reach the page as themselves. A withheld range and an unwatched
		// one are both a dash, and only the reason separates waiting from a figure never coming.
		String text = ReportText.of(this.documents.of(report()));

		assertThat(text)
				.as("the year has no answer at all — capture has not run that long")
				.contains("not enough history yet");
		assertThat(text)
				.as("the week's range is withheld, not awaited")
				.contains("suspected split in this window");
	}

	@Test
	@DisplayName("a window whose bars are missing does not read as a window that is too young")
	void nothingRecordedIsNotTooLittleHistory() {
		// A weekend 1d window on a name with a year behind it. "Not enough history yet" would
		// name a shortage this instrument does not have, and the wait it implies never ends.
		InstrumentPrices prices = new InstrumentPrices(List.of(), null,
				Map.of(ONE_DAY.extremesKey(), ObservedRange.unavailable(
						ObservedRange.Unavailable.NOTHING_RECORDED)));

		String text = ReportText.of(this.documents.of(reportOf(prices)));

		assertThat(text).contains("no prices recorded in this window");
	}
}
