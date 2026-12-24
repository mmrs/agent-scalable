package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.reports.model.Granularity;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.reports.model.ReportDocuments;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The realized report's period breakdown and its running total.
 *
 * <p>The cumulative column is the part worth testing rather than eyeballing: it depends on the
 * order of the whole series, so it is the one figure in the report that can be individually
 * plausible on every row and wrong as a column.
 */
class PnlPeriodsTest {

	private static RealizedLedgerService.Sale sale(String when, String isin, String name,
			String proceeds, String cost) {
		return new RealizedLedgerService.Sale(LocalDate.parse(when), isin, name, new BigDecimal("1"),
				new BigDecimal(proceeds), new BigDecimal(cost), null);
	}

	private static PnlReport reportOf(RealizedLedgerService.Sale... sales) {
		return PnlReport.from(LocalDate.of(2026, 8, 9), LocalTime.of(7, 30),
				SessionMode.READ_ONLY, "MONITOR",
				new RealizedLedgerService.Report(List.of(sales), List.of(), "EUR"), 0);
	}

	@Test
	@DisplayName("the report's own day is reachable, and absent when nothing sold that day")
	void todayIsItsOwnRow() {
		// What the close notice and the chat answer both read. The report date is 2026-08-09.
		PnlReport report = reportOf(
				sale("2026-08-09", "A", "Alpha", "110", "100"),
				sale("2026-08-09", "A", "Alpha", "120", "100"),
				sale("2026-08-08", "A", "Alpha", "500", "400"));

		assertThat(report.today()).get()
				.satisfies(day -> assertThat(day.sales()).isEqualTo(2))
				.satisfies(day -> assertThat(day.gain()).isEqualByComparingTo("30"));

		// A day nobody traded has no row: substituting zero would report a flat day where there
		// was no trading, and the notice would say "nothing realized" on a day it did not read.
		assertThat(reportOf(sale("2026-08-08", "A", "Alpha", "500", "400")).today()).isEmpty();
	}

	@Test
	@DisplayName("the report date's week, month and year are reachable the same way")
	void everyGrainHasItsCurrentPeriod() {
		// 2026-08-09 is a Sunday, and ISO puts it in week 32 with the Monday before it — which is
		// why the week is taken from the grouping's own key rather than counted here.
		PnlReport report = reportOf(
				sale("2026-08-09", "A", "Alpha", "110", "100"),
				sale("2026-08-04", "A", "Alpha", "220", "200"),
				sale("2026-07-15", "A", "Alpha", "330", "300"),
				sale("2025-08-09", "A", "Alpha", "440", "400"));

		assertThat(report.current(Granularity.WEEK)).get()
				.satisfies(week -> assertThat(week.key()).isEqualTo("2026-W32"))
				.satisfies(week -> assertThat(week.gain()).isEqualByComparingTo("30"));
		assertThat(report.current(Granularity.MONTH)).get()
				.satisfies(month -> assertThat(month.gain()).isEqualByComparingTo("30"));
		assertThat(report.current(Granularity.YEAR)).get()
				.as("the year holds July too, and not last August")
				.satisfies(year -> assertThat(year.gain()).isEqualByComparingTo("60"));
	}

	@Test
	@DisplayName("the running total accumulates oldest-first while the table reads newest-first")
	void cumulativeAccumulatesForwards() {
		PnlReport report = reportOf(
				sale("2026-01-15", "A", "Alpha", "110", "100"),     // +10
				sale("2026-02-15", "A", "Alpha", "220", "200"),     // +20
				sale("2026-03-15", "A", "Alpha", "330", "300"));    // +30

		List<PnlReport.ByPeriod> months = report.byPeriod(PnlReport.DEFAULT_GRAIN);

		assertThat(months).extracting(PnlReport.ByPeriod::key)
				.as("newest first, the way every other table in this report reads")
				.containsExactly("2026-03", "2026-02", "2026-01");
		assertThat(months.get(0).cumulative()).isEqualByComparingTo("60");
		assertThat(months.get(1).cumulative()).isEqualByComparingTo("30");
		assertThat(months.get(2).cumulative()).isEqualByComparingTo("10");
	}

	@Test
	@DisplayName("the newest row's cumulative is the report total")
	void newestCumulativeIsTheTotal() {
		// The one cross-check a reader will actually make, so it must hold by construction.
		PnlReport report = reportOf(
				sale("2025-11-02", "A", "Alpha", "150", "100"),
				sale("2026-04-02", "B", "Beta", "80", "120"),
				sale("2026-04-20", "A", "Alpha", "300", "250"));

		assertThat(report.byPeriod(PnlReport.DEFAULT_GRAIN).get(0).cumulative()).isEqualByComparingTo(report.total());
		assertThat(report.byYear().get(0).cumulative()).isEqualByComparingTo(report.total());
	}

	@Test
	@DisplayName("months sort by date, not by the text of a ragged key")
	void monthsSortChronologically() {
		// "2026-9" would sort after "2026-10" and put the running total out of order while every
		// individual row still looked right.
		PnlReport report = reportOf(
				sale("2026-09-01", "A", "Alpha", "110", "100"),
				sale("2026-10-01", "A", "Alpha", "230", "200"));

		assertThat(report.byPeriod(PnlReport.DEFAULT_GRAIN)).extracting(PnlReport.ByPeriod::key)
				.containsExactly("2026-10", "2026-09");
		assertThat(report.byPeriod(PnlReport.DEFAULT_GRAIN).get(0).cumulative()).isEqualByComparingTo("40");
	}

	@Test
	@DisplayName("sales in the same period are summed, not listed twice")
	void samePeriodIsMerged() {
		PnlReport report = reportOf(
				sale("2026-05-04", "A", "Alpha", "110", "100"),
				sale("2026-05-19", "B", "Beta", "220", "200"));

		assertThat(report.byPeriod(PnlReport.DEFAULT_GRAIN)).hasSize(1);
		assertThat(report.byPeriod(PnlReport.DEFAULT_GRAIN).get(0).sales()).isEqualTo(2);
		assertThat(report.byPeriod(PnlReport.DEFAULT_GRAIN).get(0).gain()).isEqualByComparingTo("30");
	}

	@Test
	@DisplayName("an instrument carries its proceeds and cost, not only the difference")
	void instrumentCarriesBothSides() {
		// €10 realized says nothing about whether it came from €1,010 against €1,000 or €20
		// against €10, and those are different facts about a position.
		PnlReport report = reportOf(
				sale("2026-05-04", "A", "Alpha", "1010", "1000"),
				sale("2026-06-04", "A", "Alpha", "20", "10"));

		PnlReport.ByInstrument alpha = report.byInstrument().get(0);
		assertThat(alpha.proceeds()).isEqualByComparingTo("1030");
		assertThat(alpha.cost()).isEqualByComparingTo("1010");
		assertThat(alpha.gain()).isEqualByComparingTo("20");
		assertThat(alpha.proceeds().subtract(alpha.cost()))
				.as("the three must agree, or one of them is decoration")
				.isEqualByComparingTo(alpha.gain());
	}

	@Test
	@DisplayName("a loss carries through both breakdowns")
	void lossesAreNotSwallowed() {
		PnlReport report = reportOf(sale("2026-05-04", "A", "Alpha", "80", "100"));

		assertThat(report.byPeriod(PnlReport.DEFAULT_GRAIN).get(0).gain()).isEqualByComparingTo("-20");
		assertThat(report.byPeriod(PnlReport.DEFAULT_GRAIN).get(0).cumulative()).isEqualByComparingTo("-20");
		assertThat(report.byInstrument().get(0).gain()).isEqualByComparingTo("-20");
	}

	@Test
	@DisplayName("no sales means no periods, rather than a zero row")
	void emptyIsEmpty() {
		PnlReport report = reportOf();

		assertThat(report.byPeriod(PnlReport.DEFAULT_GRAIN)).isEmpty();
		assertThat(report.byYear()).isEmpty();
		assertThat(report.hasSales()).isFalse();
	}

	@Test
	@DisplayName("a day is its own period, keyed so it sorts as text")
	void daily() {
		PnlReport report = reportOf(
				sale("2026-05-04", "A", "Alpha", "110", "100"),
				sale("2026-05-04", "B", "Beta", "220", "200"),
				sale("2026-05-19", "A", "Alpha", "330", "300"));

		assertThat(report.byPeriod(Granularity.DAY))
				.extracting(PnlReport.ByPeriod::key)
				.containsExactly("2026-05-19", "2026-05-04");
		assertThat(report.byPeriod(Granularity.DAY).get(1).sales())
				.as("two sales on one day are one row, not two")
				.isEqualTo(2);
	}

	@Test
	@DisplayName("a week is the ISO week, and January's split week keeps its own year")
	void weeklyUsesIsoWeekBasedYear() {
		// 29 December 2025 is a Monday in ISO week 1 of 2026, and 4 January 2026 is the Sunday
		// that ends it. Keyed by calendar year they would split into 2025-W01 and 2026-W01 — two
		// rows for one week, one of them filed under a year that week never ran in.
		PnlReport report = reportOf(
				sale("2025-12-29", "A", "Alpha", "110", "100"),
				sale("2026-01-04", "A", "Alpha", "220", "200"));

		assertThat(report.byPeriod(Granularity.WEEK))
				.extracting(PnlReport.ByPeriod::key)
				.containsExactly("2026-W01");
		assertThat(report.byPeriod(Granularity.WEEK).get(0).sales()).isEqualTo(2);
	}

	@Test
	@DisplayName("week keys zero-pad, so they sort as text in true order")
	void weekKeysSortAsText() {
		PnlReport report = reportOf(
				sale("2026-02-02", "A", "Alpha", "110", "100"),      // W06
				sale("2026-06-01", "A", "Alpha", "220", "200"));     // W23

		// "2026-W6" would sort after "2026-W23" and put the running total out of order while
		// every individual row still looked right.
		assertThat(report.byPeriod(Granularity.WEEK))
				.extracting(PnlReport.ByPeriod::key)
				.containsExactly("2026-W23", "2026-W06");
	}

	@Test
	@DisplayName("every grouping the page offers is carried into it")
	void seriesCarriesEveryGrouping() {
		ReportDocument.Series series = ReportText.series(ReportDocuments.pnl(
				reportOf(sale("2026-05-04", "A", "Alpha", "110", "100")), 25), "Over time");

		assertThat(series.grains()).extracting(ReportDocument.Grain::key)
				.containsExactly("day", "week", "month", "year");
		assertThat(series.grains().getFirst().periods()).hasSize(1);
	}

	@Test
	@DisplayName("the serialised series is already rounded, so the page never rounds a figure")
	void seriesIsRoundedForTheClient() {
		// A half-cent sent raw would be rounded by the browser under rules of its own, and the
		// chart and the table would then disagree by a cent.
		assertThat(ReportText.period(ReportDocuments.pnl(
				reportOf(sale("2026-05-04", "A", "Alpha", "100.125", "100")), 25), "Over time", "month", "2026-05"))
				.containsExactly("1", "0.13", "0.13", "—");
	}

	@Test
	@DisplayName("the year's net carries its monthly average, over twelve")
	void netCarriesTheMonthlyAverage() {
		ReportDocument page = ReportDocuments.pnl(reportOf(
				sale("2026-02-01", "A", "Alpha", "1330", "100"),   // +1230
				sale("2026-03-01", "B", "Beta", "70", "100")), 25);   // -30

		assertThat(page.blocks()).filteredOn(ReportDocument.Stats.class::isInstance).first()
				.extracting(block -> ((ReportDocument.Stats) block).stats().get(2).lines().getFirst().text())
				.isEqualTo("avg €100.00 / month");
	}

	@Test
	@DisplayName("the year's losses are named by instrument, with the worst exit dated")
	void yearLossesAreNamed() {
		// The by-instrument table nets a name's losses away inside its total, so a losing-sales
		// figure several times the net-negative names reads as an error until the exits are listed.
		// Alpha here is a net WINNER (+50 −30 −15 = +5) and must still appear among the losses.
		PnlReport report = reportOf(
				sale("2026-02-01", "A", "Alpha", "150", "100"),   // +50
				sale("2026-03-01", "A", "Alpha", "70", "100"),    // -30, Alpha's worst
				sale("2026-05-01", "A", "Alpha", "85", "100"),    // -15
				sale("2026-04-01", "B", "Beta", "60", "100"),     // -40
				sale("2025-06-01", "C", "Gamma", "10", "100"));   // -90, wrong year

		List<PnlReport.YearLoss> losses = report.currentYearLosses();

		assertThat(losses).extracting(PnlReport.YearLoss::isin)
				.as("worst total first, and 2025's loss stays out of a 2026 breakdown")
				.containsExactly("A", "B");
		PnlReport.YearLoss alpha = losses.get(0);
		assertThat(alpha.loss()).isEqualByComparingTo("-45");
		assertThat(alpha.sales()).isEqualTo(2);
		assertThat(alpha.worstSale()).isEqualByComparingTo("-30");
		assertThat(alpha.worstOn()).isEqualTo(LocalDate.parse("2026-03-01"));
	}

	@Test
	@DisplayName("a year of only winning sales reports no losses at all")
	void winningYearHasNoLosses() {
		// The half that proves the filter filters: were the sign test inverted or dropped, the
		// winners themselves would appear here and the table above would pass regardless.
		PnlReport report = reportOf(sale("2026-02-01", "A", "Alpha", "150", "100"));

		assertThat(report.currentYearLosses()).isEmpty();
	}
}
