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

	@Test
	@DisplayName("the session badge is stamped here too")
	void stampsMode() {
		assertThat(this.renderer.render(new PnlReport(LocalDate.of(2026, 8, 9), "EUR",
				SessionMode.UNKNOWN, "MONITOR", List.of(), List.of(), BigDecimal.ZERO)))
				.contains("SC SESSION UNKNOWN");
	}
}
