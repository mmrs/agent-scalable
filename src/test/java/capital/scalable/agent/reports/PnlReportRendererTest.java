package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.reports.model.SortableTable;
import capital.scalable.agent.reports.service.ReportRendererService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A realized figure is a tax figure, so what the document omits matters as much as what it shows.
 */
class PnlReportRendererTest extends BaseIT {

	@Autowired
	private ReportRendererService renderer;

	private static RealizedLedgerService.Sale sale(String isin, String name, String day,
			String proceeds, String cost) {
		return new RealizedLedgerService.Sale(LocalDate.parse(day), isin, name, new BigDecimal("10"),
				new BigDecimal(proceeds), new BigDecimal(cost), null);
	}

	private static PnlReport report(List<RealizedLedgerService.Sale> sales,
			List<RealizedLedgerService.Unmatched> unmatched) {
		BigDecimal total = sales.stream().map(RealizedLedgerService.Sale::gain)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		return new PnlReport(LocalDate.of(2026, 8, 9), "EUR", SessionMode.READ_ONLY, "MONITOR",
				sales, unmatched, total);
	}

	@Test
	@DisplayName("the headline total is rendered with its sign")
	void rendersTotal() {
		String html = this.renderer.render(report(
				List.of(sale("A", "Alpha", "2026-03-10", "1200", "1000")), List.of()));

		assertThat(html).contains("200.00").contains("EUR");
	}

	@Test
	@DisplayName("a loss renders as a loss, not an absolute value")
	void rendersLoss() {
		String html = this.renderer.render(report(
				List.of(sale("A", "Alpha", "2026-03-10", "800", "1000")), List.of()));

		assertThat(html).contains("-200.00");
	}

	@Test
	@DisplayName("unmatched sales are stated prominently and excluded from the total")
	void statesUnmatched() {
		// A total that quietly excludes sales with no cost basis reads as complete when it is not.
		String html = this.renderer.render(report(
				List.of(sale("A", "Alpha", "2026-03-10", "1200", "1000")),
				List.of(new RealizedLedgerService.Unmatched(LocalDate.parse("2026-07-30"), "B",
						"Never Bought PLC", new BigDecimal("25")))));

		assertThat(html).contains("had no matching purchase");
		assertThat(html).contains("Never Bought PLC");
		assertThat(html).contains("never given an invented one");
	}

	@Test
	@DisplayName("no sales says so rather than rendering empty tables")
	void statesNoSales() {
		String html = this.renderer.render(report(List.of(), List.of()));

		assertThat(html).contains("nothing realized to report");
		assertThat(html).doesNotContain("By instrument");
	}

	@Test
	@DisplayName("sales aggregate per instrument and per year")
	void aggregates() {
		PnlReport report = report(List.of(
				sale("A", "Alpha", "2025-03-10", "1200", "1000"),
				sale("A", "Alpha", "2026-04-10", "1500", "1000"),
				sale("B", "Beta", "2026-05-10", "900", "1000")), List.of());

		assertThat(report.byInstrument()).extracting(PnlReport.ByInstrument::name)
				.containsExactly("Alpha", "Beta");          // largest gain first
		assertThat(report.byInstrument().get(0).gain()).isEqualByComparingTo("700");
		assertThat(report.byYear()).extracting(PnlReport.ByYear::year)
				.containsExactly(2026, 2025);               // most recent first
		assertThat(report.byYear().get(0).gain()).isEqualByComparingTo("400");
	}

	@Test
	@DisplayName("the losses table is collapsed behind a summary that states its size")
	void collapsesLosses() {
		// Dozens of rows buried the rest of the report on a phone; collapsed, the summary line
		// must still say how much it hides.
		String html = this.renderer.render(report(List.of(
				sale("A", "Alpha", "2026-03-10", "800", "1000"),
				sale("B", "Beta", "2026-04-10", "700", "1000")), List.of()));

		assertThat(html).contains("<details");
		assertThat(html).contains("Losses came from 2 name(s)");
	}

	@Test
	@DisplayName("the losses table sorts by its columns, with the money read from data-value")
	void sortsLosses() {
		String html = this.renderer.render(report(List.of(
				sale("A", "Alpha", "2026-03-10", "800", "1000")), List.of()));
		String losses = html.substring(html.indexOf("Losses came from"));

		assertThat(losses).contains("<table class=\"sortable paged\">")
				.contains("<th class=\"sort\" data-type=\"num\">worst single exit</th>")
				.contains("data-value=\"-200");
	}

	@Test
	@DisplayName("a name's logo sits left of it, in both tables that name instruments")
	void rendersLogosBesideNames() {
		String html = this.renderer.render(
				report(List.of(sale("A", "Alpha", "2026-03-10", "800", "1000")), List.of()),
				Map.of("A", "data:image/png;base64,AAAA"));

		// Twice: the by-instrument table and the losing-names table both key on the same ISIN.
		assertThat(html).contains("data:image/png;base64,AAAA")
				.contains("class=\"logo\"");
		assertThat(StringUtils.countOccurrencesOf(html, "data:image/png;base64,AAAA")).isEqualTo(2);
	}

	@Test
	@DisplayName("a name with no logo renders without one rather than with a broken image")
	void rendersWithoutMissingLogos() {
		String html = this.renderer.render(
				report(List.of(sale("A", "Alpha", "2026-03-10", "800", "1000")), List.of()),
				Map.of());

		assertThat(html).doesNotContain("class=\"logo\"").contains("Alpha");
	}

	/**
	 * The report is read as a chat attachment far more often than in a browser, and Telegram's
	 * viewer strips {@code <script>}. These four pin the whole over-time section to markup.
	 */
	@Test
	@DisplayName("every grouping is rendered, not only the one the page opens on")
	void rendersEveryGrouping() {
		String html = this.renderer.render(report(List.of(
				sale("A", "Alpha", "2025-03-10", "1200", "1000"),
				sale("A", "Alpha", "2026-04-10", "1500", "1000")), List.of()));

		assertThat(html).contains("data-grain=\"day\"").contains("data-grain=\"week\"")
				.contains("data-grain=\"month\"").contains("data-grain=\"year\"");
		// A key only that grouping produces, so a block cannot be counted without its rows.
		assertThat(html).contains("2026-04-10").contains("2026-W15").contains("2026-04")
				.contains(">2026<");
	}

	@Test
	@DisplayName("the grouping switch is markup, and carries a rule per grouping")
	void switchesWithoutScript() {
		String html = this.renderer.render(report(
				List.of(sale("A", "Alpha", "2026-04-10", "1500", "1000")), List.of()));

		assertThat(html).doesNotContain("<select");
		assertThat(html).contains("id=\"grain-month\"").contains("for=\"grain-month\"");
		for (String key : List.of("day", "week", "month", "year")) {
			assertThat(html).contains(
					"html:not(.js) #grain-" + key + ":checked~[data-grain=" + key + "]");
		}
		// Month is what a reader who changes nothing sees, and only month.
		assertThat(html).contains("id=\"grain-month\" checked=\"checked\"");
		assertThat(html).doesNotContain("id=\"grain-day\" checked")
				.doesNotContain("id=\"grain-week\" checked")
				.doesNotContain("id=\"grain-year\" checked");
	}

	@Test
	@DisplayName("the chart is in the file rather than drawn on arrival")
	void rendersChartServerSide() {
		String html = this.renderer.render(report(List.of(
				sale("A", "Alpha", "2026-03-10", "1200", "1000"),
				sale("B", "Beta", "2026-04-10", "900", "1000")), List.of()));

		// One per grouping, both series plotted, and none of it waiting on the page's script.
		assertThat(StringUtils.countOccurrencesOf(html, "<div class=\"chart\"><svg viewBox="))
				.isEqualTo(4);
		assertThat(StringUtils.countOccurrencesOf(html, "<svg viewBox=\"0 0 860 420\""))
				.isEqualTo(4);
		// Each series in its own panel, so a period's figure is not flattened by the running total.
		assertThat(html).contains("<polyline class=\"cumline\"").contains("<rect class=\"gainbar\"")
				.contains(">Cumulative</text>").contains(">Realized in period</text>");
	}

	@Test
	@DisplayName("a control that cannot work without script is not shown without it")
	void hidesTheRangeUntilScriptRuns() {
		// The From/To pair and All filter nothing where no script runs, and read as a broken page.
		String html = this.renderer.render(report(
				List.of(sale("A", "Alpha", "2026-04-10", "1500", "1000")), List.of()));

		assertThat(html).contains("class=\"range js-only\"");
		assertThat(html).contains(".grainstatic, .js-only { display:none; }");
		assertThat(html).contains("html.js .js-only { display:block; }");
	}

	@Test
	@DisplayName("the by-instrument table can be re-sorted without script, on the order it opens")
	void sortsWithoutScript() {
		String html = this.renderer.render(report(List.of(
				sale("A", "Alpha", "2026-03-10", "1200", "1000"),
				sale("B", "Beta", "2026-04-10", "900", "1000")), List.of()));

		// One rank per column on every row, and a radio pair per column to choose between them.
		// Counted on --c6, which only the seven-column by-instrument table has.
		assertThat(StringUtils.countOccurrencesOf(html, "--c6:")).isEqualTo(2);
		assertThat(html).containsPattern("style=\"--c0:\\d+;--c1:\\d+;--c2:\\d+;--c3:\\d+;"
				+ "--c4:\\d+;--c5:\\d+;--c6:\\d+;\"");
		assertThat(StringUtils.countOccurrencesOf(html, "id=\"srt-inst-")).isEqualTo(14);
		// The rendered order is the server's, so the radio that opens checked must reproduce it.
		assertThat(html).contains("data-sort=\"5:num:desc\"")
				.contains("id=\"srt-inst-5-desc\" checked=\"checked\"");
		assertThat(html).contains("html:not(.js) #srt-inst-5-desc:checked~.scroll td"
				+ "{order:calc(0 - var(--c5))}");
	}

	@Test
	@DisplayName("every table a reader sees without script can be re-sorted there")
	void sortsEveryTableWithoutScript() {
		// The gap this closes: "Total by instrument" re-sorted on a phone while "Over time" did
		// not, which reads as a page half-finished rather than one with a reason.
		String html = this.renderer.render(report(List.of(
				sale("A", "Alpha", "2025-03-10", "1200", "1000"),
				sale("B", "Beta", "2026-04-10", "900", "1000")), List.of()));

		// The income tables render only when there is income; PnlIncomeSectionTest owns those.
		for (String table : List.of("per-day", "per-week", "per-month", "per-year", "inst")) {
			assertThat(html)
					.as("%s carries the grid it is reordered in", table)
					.contains("#" + table + "-grid{grid-template-columns:");
			assertThat(html)
					.as("%s opens on a column, descending", table)
					.contains("id=\"srt-" + table + "-");
		}
		// Nothing sortable is left behind. A table still carrying the bare class was added
		// without its no-script half; the one that legitimately does is the table the script
		// fills, which no reader without script ever sees.
		assertThat(StringUtils.countOccurrencesOf(html, "<table class=\"sortable\""))
				.as("only the script-filled period table may be sortable by script alone")
				.isEqualTo(0);
		assertThat(html).contains("<table class=\"sortable periods\"");
	}

	@Test
	@DisplayName("no two tables share a sort id")
	void keepsSortIdsDistinct() {
		// They did: the year grouping and income-by-year both answered to "year", which put two
		// tables on one radio group — sorting one silently reordered the other.
		List<String> ids = report(List.of(), List.of()).sortableTables().stream()
				.map(SortableTable::id).toList();

		assertThat(ids).doesNotHaveDuplicates().hasSize(9);
	}

	@Test
	@DisplayName("reordering is guarded, so an engine without it keeps the server's order")
	void guardsTheGridPath() {
		// Ungated, a table turned into a grid by an engine that cannot lay its rows out as one
		// comes apart — worse than not offering the sort at all.
		String html = this.renderer.render(report(
				List.of(sale("A", "Alpha", "2026-03-10", "1200", "1000")), List.of()));

		assertThat(html).contains("@supports (display: contents)");
		int guard = html.indexOf("@supports (display: contents)");
		assertThat(html.indexOf("table.csssort { display:grid")).isGreaterThan(guard);
	}

	@Test
	@DisplayName("a header that cannot sort stops saying it can")
	void dropsTheAffordanceWithoutScript() {
		// A dead arrow reads as a broken page rather than a static one.
		String html = this.renderer.render(report(
				List.of(sale("A", "Alpha", "2026-03-10", "1200", "1000")), List.of()));

		assertThat(html).contains("html:not(.js) th.sort::after { content:none; }")
				.contains("html:not(.js) th.sort { cursor:default; }");
	}

	@Test
	@DisplayName("a period key stays on one line, however narrow the screen")
	void keepsThePeriodKeyWhole() {
		// The first column wraps so a long instrument name can; a date is not a name, and
		// "2026-01-14" broken at its hyphens reads as two keys. The table scrolls instead.
		String html = this.renderer.render(report(
				List.of(sale("A", "Alpha", "2026-03-10", "1200", "1000")), List.of()));

		assertThat(html).contains(".periods th:first-child, .periods td:first-child "
				+ "{ white-space:nowrap;");
		// Both of them: the four rendered groupings and the one the script fills.
		assertThat(StringUtils.countOccurrencesOf(html, "class=\"periods csssort\"")).isEqualTo(4);
		assertThat(html).contains("<table class=\"sortable periods\" data-sort=\"0:text:desc\">");
	}

	@Test
	@DisplayName("the session badge is stamped here too")
	void stampsMode() {
		assertThat(this.renderer.render(new PnlReport(LocalDate.of(2026, 8, 9), "EUR",
				SessionMode.UNKNOWN, "MONITOR", List.of(), List.of(), BigDecimal.ZERO)))
				.contains("SC SESSION UNKNOWN");
	}
}
