package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.service.ProjectionCalculatorService;
import capital.scalable.agent.config.ProjectionProperties;
import capital.scalable.agent.portfolio.entity.AccountValueEntity.Source;
import capital.scalable.agent.portfolio.service.AccountValueHistoryService;
import capital.scalable.agent.reports.model.ProjectionReport;
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** The projection page as the reader gets it, asserted on the document rather than the model. */
class ProjectionReportRendererTest extends BaseIT {

	private static final LocalDate START = LocalDate.of(2025, 10, 2);

	private static final LocalDate TODAY = LocalDate.of(2026, 10, 2);


	@Autowired
	private ReportDocumentService documents;

	private static final ProjectionCalculatorService CALCULATOR = new ProjectionCalculatorService(
			new ProjectionProperties(List.of(3, 12, 60), List.of(new BigDecimal("0.05")),
					List.of("Dividend * (Transfer *)")));

	private static ObservedCashFlow deposit(LocalDate on, String amount, String description) {
		return new ObservedCashFlow("tx-" + amount, on.atTime(9, 0), CashFlowKind.DEPOSIT,
				"SETTLED", description, "EUR", new BigDecimal(amount));
	}

	private static ProjectionReport report(SessionMode mode, String total, String monthly) {
		return report(mode, total, monthly, List.of());
	}

	private static ProjectionReport report(SessionMode mode, String total, String monthly,
			List<AccountValueHistoryService.Point> history) {
		return new ProjectionReport(TODAY, LocalTime.of(23, 15), mode, "MONITOR",
				CALCULATOR.project(TODAY, "EUR", List.of(
						deposit(START, "1000", "Sent from Revolut"),
						deposit(START.plusMonths(3), "6.77",
								"Dividend US7475251036 (Transfer Baader Bank)")),
						0, null, total == null ? null : new BigDecimal(total),
						new BigDecimal("40"), monthly == null ? null : new BigDecimal(monthly)),
				3, history, null);
	}

	@Test
	@DisplayName("kept days draw total, contribution and lifetime P/L, and a rebuild says it is one")
	void rendersAccountValueHistory() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, "1100", null, List.of(
				new AccountValueHistoryService.Point(TODAY.minusDays(1), new BigDecimal("920"),
						new BigDecimal("1000"), new BigDecimal("-80.00"), Source.RECONSTRUCTED),
				new AccountValueHistoryService.Point(TODAY, new BigDecimal("1093.23"),
						new BigDecimal("1000"), new BigDecimal("93.23"), Source.OBSERVED)))));

		assertThat(text).contains("Lifetime P/L over time")
				.contains("Broker total").contains("Net contribution").contains("93.23");
		assertThat(ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, "1100", null))))
				.doesNotContain("Lifetime P/L over time");
	}

	@Test
	@DisplayName("the page carries no mode badges: the console shows the session")
	void stampsModes() {
		String text = ReportText.of(this.documents.of(report(SessionMode.UNKNOWN, "1100", null)));

		assertThat(text).doesNotContain("SC SESSION").doesNotContain("AGENT MONITOR");
	}

	@Test
	@DisplayName("the headline carries net contribution, the broker total, lifetime P/L and the rate")
	void rendersHeadline() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, "1100", null)));

		assertThat(text).contains("€1,000.00").contains("€1,100.00")
				.contains("of which cash €40.00").contains("+€100.00").contains("10.0%");
	}

	@Test
	@DisplayName("the chart draws every scenario and the legend names each one")
	void chartsEveryScenario() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, "1100", null)));

		assertThat(text).contains("Measured · 10.0% a year").contains("Zero growth")
				.contains("Configured · 5.0% a year");
	}

	@Test
	@DisplayName("the basis notices are on the page, not in a footnote nobody opens")
	void carriesNotices() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, "1100", null)));

		assertThat(text).contains("not a forecast, and not advice")
				.contains("Pre-tax on unrealized gains")
				.contains("Based on the cash history from 2025-10-02 to 2026-10-02.")
				.contains("Assumes no future contribution.");
	}

	@Test
	@DisplayName("an excluded movement is listed with the pattern that excluded it")
	void listsExclusions() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, "1100", null)));

		assertThat(text).contains("Dividend US7475251036 (Transfer Baader Bank)")
				.contains("Dividend * (Transfer *)")
				.contains("movement(s) not counted");
	}

	@Test
	@DisplayName("a missing broker total renders the reason and no projection")
	void rendersUnavailable() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, null, null)));

		assertThat(text).contains("did not supply the account's total value")
				.contains("Not supplied by the broker").doesNotContain("Where the total goes");
	}

	@Test
	@DisplayName("a scenario that runs out says when, never a negative value")
	void rendersDepletion() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, "1100", "-500")));

		assertThat(text).contains("runs out in month");
	}

	@Test
	@DisplayName("lifetime P/L is broken into signed parts that end in the lifetime figure")
	void rendersBreakdown() {
		ProjectionReport report = new ProjectionReport(TODAY, LocalTime.of(23, 15),
				SessionMode.READ_ONLY, "MONITOR", CALCULATOR.project(TODAY, "EUR",
						List.of(deposit(START, "1000", "Sent from Revolut")), 0, null,
						new BigDecimal("1100"), null, null,
						new ProjectionCalculatorService.Components(new BigDecimal("300"), 0,
								new BigDecimal("-250"), 0, new BigDecimal("12.50"),
								new BigDecimal("-4.25"), new BigDecimal("-4.99"))), 3, List.of(), null);

		String text = ReportText.of(this.documents.of(report));

		assertThat(text).contains("Where lifetime P/L comes from")
				.contains("+€300.00").contains("−€250.00").contains("+€12.50").contains("−€4.25")
				.contains("Broker fees").contains("−€4.99").contains("+€46.74").contains("the P&L report's total");
	}

	@Test
	@DisplayName("the same report lays out the same twice")
	void serverDrawnAndStable() {
		ProjectionReport report = report(SessionMode.READ_ONLY, "1100", null);

		assertThat(this.documents.of(report)).isEqualTo(this.documents.of(report));
	}

	@Test
	@DisplayName("the chart is handed the server's own monthly values, month by month")
	void hoverReadsServerValues() {
		ProjectionReport report = report(SessionMode.READ_ONLY, "1100", null);

		assertThat(report.months()).hasSize(61).startsWith("2026-10");
		assertThat(ReportText.series(this.documents.of(report), "Where the total goes").grains().getFirst().periods())
				.hasSize(61);
		assertThat(ReportText.period(this.documents.of(report), "Where the total goes", "month", "2026-10"))
				.containsOnly("1100.00");
	}
}
