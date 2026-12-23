package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.reports.model.ReportDocument.Column;
import capital.scalable.agent.reports.model.ReportDocument.Row;
import capital.scalable.agent.reports.model.ReportDocument.Table;
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A realized figure is a tax figure, so what the document omits matters as much as what it shows.
 */
class PnlReportRendererTest extends BaseIT {

	@Autowired
	private ReportDocumentService documents;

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
		String text = ReportText.of(this.documents.of(report(
				List.of(sale("A", "Alpha", "2026-03-10", "1200", "1000")), List.of())));

		assertThat(text).contains("200.00").contains("EUR");
	}

	@Test
	@DisplayName("a loss renders as a loss, not an absolute value")
	void rendersLoss() {
		String text = ReportText.of(this.documents.of(report(
				List.of(sale("A", "Alpha", "2026-03-10", "800", "1000")), List.of())));

		assertThat(text).contains("-€200.00");
	}

	@Test
	@DisplayName("unmatched sales are stated prominently and excluded from the total")
	void statesUnmatched() {
		// A total that quietly excludes sales with no cost basis reads as complete when it is not.
		String text = ReportText.of(this.documents.of(report(
				List.of(sale("A", "Alpha", "2026-03-10", "1200", "1000")),
				List.of(new RealizedLedgerService.Unmatched(LocalDate.parse("2026-07-30"), "B",
						"Never Bought PLC", new BigDecimal("25"))))));

		assertThat(text).contains("had no matching purchase");
		assertThat(text).contains("Never Bought PLC");
		assertThat(text).contains("never given an invented one");
	}

	@Test
	@DisplayName("no sales says so rather than rendering empty tables")
	void statesNoSales() {
		String text = ReportText.of(this.documents.of(report(List.of(), List.of())));

		assertThat(text).contains("nothing realized to report");
		assertThat(text).doesNotContain("Total by instrument");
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
		String text = ReportText.of(this.documents.of(report(List.of(
				sale("A", "Alpha", "2026-03-10", "800", "1000"),
				sale("B", "Beta", "2026-04-10", "700", "1000")), List.of())));

		assertThat(text).contains("Losses came from 2 name(s)");
	}

	@Test
	@DisplayName("the losses table sorts by its columns, on the money itself")
	void sortsLosses() {
		Table losses = ReportText.table(this.documents.of(report(List.of(
				sale("A", "Alpha", "2026-03-10", "800", "1000")), List.of())), "Name");

		assertThat(losses.columns()).extracting(Column::label).contains("Worst single exit");
		assertThat(losses.rows().getFirst().cells().get(2).order()).isEqualByComparingTo("-200");
	}

	@Test
	@DisplayName("both tables that name instruments carry the ISIN its logo is found by")
	void rendersLogosBesideNames() {
		ReportDocument document = this.documents.of(
				report(List.of(sale("A", "Alpha", "2026-03-10", "800", "1000")), List.of()));

		assertThat(ReportText.table(document, "Name").rows()).extracting(Row::isin).containsExactly("A");
		assertThat(ReportText.table(document, "Instrument").rows()).extracting(Row::isin).containsExactly("A");
	}

	@Test
	@DisplayName("every grouping is rendered, not only the one the page opens on")
	void rendersEveryGrouping() {
		String text = ReportText.of(this.documents.of(report(List.of(
				sale("A", "Alpha", "2025-03-10", "1200", "1000"),
				sale("A", "Alpha", "2026-04-10", "1500", "1000")), List.of())));

		assertThat(text).contains("Day").contains("Week").contains("Month").contains("Year");
		// A key only that grouping produces, so a block cannot be counted without its rows.
		assertThat(text).contains("2026-04-10").contains("2026-W15").contains("2026-04")
				.contains("\n2026\n");
	}

	@Test
	@DisplayName("the page carries no session badge")
	void stampsMode() {
		assertThat(ReportText.of(this.documents.of(new PnlReport(LocalDate.of(2026, 8, 9), "EUR",
				SessionMode.UNKNOWN, "MONITOR", List.of(), List.of(), BigDecimal.ZERO))))
				.doesNotContain("SC SESSION");
	}
}
