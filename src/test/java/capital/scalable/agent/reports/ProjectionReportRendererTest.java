package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.Instant;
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
import capital.scalable.agent.reports.service.ReportRendererService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** The projection page as the reader gets it, asserted on the document rather than the model. */
class ProjectionReportRendererTest extends BaseIT {

	private static final LocalDate START = LocalDate.of(2025, 10, 2);

	private static final LocalDate TODAY = LocalDate.of(2026, 10, 2);

	private static final Instant WRITTEN = Instant.parse("2026-10-02T21:15:00Z");

	@Autowired
	private ReportRendererService renderer;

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
				3, history, null, WRITTEN);
	}

	@Test
	@DisplayName("kept days draw total, contribution and lifetime P/L, and a rebuild says it is one")
	void rendersAccountValueHistory() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, "1100", null, List.of(
				new AccountValueHistoryService.Point(TODAY.minusDays(1), new BigDecimal("920"),
						new BigDecimal("1000"), new BigDecimal("-80.00"), Source.RECONSTRUCTED),
				new AccountValueHistoryService.Point(TODAY, new BigDecimal("1093.23"),
						new BigDecimal("1000"), new BigDecimal("93.23"), Source.OBSERVED))));

		assertThat(html).contains("Lifetime P/L over time")
				.contains("polyline class=\"totalline\"").contains("polyline class=\"contribline\"")
				.contains("polyline class=\"lifetimeline\"")
				.contains("Rebuilt, not stated by the broker").contains("93.23")
				.contains("data-grain=\"year\"").contains("\"year\":[{\"key\":\"" + TODAY.getYear())
				.contains(TODAY.minusDays(1).toString());
		assertThat(this.renderer.render(report(SessionMode.READ_ONLY, "1100", null)))
				.doesNotContain("Lifetime P/L over time");
	}

	@Test
	@DisplayName("the session mode and agent mode are stamped, UNKNOWN as UNKNOWN")
	void stampsModes() {
		String html = this.renderer.render(report(SessionMode.UNKNOWN, "1100", null));

		assertThat(html).contains("SC SESSION UNKNOWN").contains("AGENT MONITOR")
				.doesNotContain("SC SESSION READ-ONLY");
	}

	@Test
	@DisplayName("the headline carries net contribution, the broker total, lifetime P/L and the rate")
	void rendersHeadline() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, "1100", null));

		assertThat(html).contains("€1,000.00").contains("€1,100.00")
				.contains("of which cash €40.00").contains("+€100.00").contains("10.0%");
	}

	@Test
	@DisplayName("the chart draws every scenario and the legend names each one")
	void chartsEveryScenario() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, "1100", null));

		assertThat(html).contains("<polyline class=\"measuredline\"")
				.contains("<polyline class=\"zeroline\"")
				.contains("<polyline class=\"configline c0\"")
				.contains("Measured · 10.0% a year").contains("Zero growth")
				.contains("Configured · 5.0% a year");
	}

	@Test
	@DisplayName("the basis notices are on the page, not in a footnote nobody opens")
	void carriesNotices() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, "1100", null));

		assertThat(html).contains("not a forecast, and not advice")
				.contains("Pre-tax on unrealized gains")
				.contains("Based on the cash history from 2025-10-02 to 2026-10-02.")
				.contains("Assumes no future contribution.");
	}

	@Test
	@DisplayName("an excluded movement is listed with the pattern that excluded it")
	void listsExclusions() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, "1100", null));

		assertThat(html).contains("Dividend US7475251036 (Transfer Baader Bank)")
				.contains("Dividend * (Transfer *)")
				// The table the cash flow report shows too, closed until opened.
				.contains("<details class=\"exclusions\">")
				.contains("movement(s) not counted</summary>")
				.doesNotContain("<details class=\"exclusions\" open");
	}

	@Test
	@DisplayName("a missing broker total renders the reason and no projection")
	void rendersUnavailable() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, null, null));

		assertThat(html).contains("did not supply the account&#39;s total value")
				.contains("Not supplied by the broker").doesNotContain("<polyline");
	}

	@Test
	@DisplayName("a scenario that runs out says when, never a negative value")
	void rendersDepletion() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, "1100", "-500"));

		assertThat(html).contains("runs out in month");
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
								new BigDecimal("-4.25"))), 3, List.of(), null, WRITTEN);

		String html = this.renderer.render(report);

		assertThat(html).contains("Where lifetime P/L comes from")
				.contains("+300.00").contains("−250.00").contains("+12.50").contains("−4.25")
				.contains("+41.75").contains("the P&amp;L report's total");
	}

	@Test
	@DisplayName("the chart is whole before any script runs, and renders the same twice")
	void serverDrawnAndStable() {
		ProjectionReport report = report(SessionMode.READ_ONLY, "1100", null);

		String html = this.renderer.render(report);

		// Telegram strips script: the drawn lines must already be in the markup ahead of it.
		// Counted from the body: the one script in the head only applies a chosen theme.
		int body = html.indexOf("<body");
		assertThat(html.indexOf("<polyline")).isGreaterThan(body).isLessThan(html.indexOf("<script", body));
		assertThat(this.renderer.render(report)).isEqualTo(html);
	}

	@Test
	@DisplayName("the hover is handed the server's own monthly values, month by month")
	void hoverReadsServerValues() {
		ProjectionReport report = report(SessionMode.READ_ONLY, "1100", null);

		String html = this.renderer.render(report);

		assertThat(report.months()).hasSize(61).startsWith("2026-10");
		assertThat(html).contains("const KEYS = [\"2026-10\"")
				.contains("\"label\":\"Measured · 10.0% a year\"")
				.contains("1100.00");
	}

	@Test
	@DisplayName("the figures carry a counter key each, and the roll reads only what the page shows")
	void figuresAreCounted() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, "1100", null));

		assertThat(html).contains("data-count=\"total\">€1,100.00<")
				.contains("data-count=\"lifetime\"").contains("data-count=\"rate\"")
				.contains("data-count=\"contribution\"").contains("data-count=\"horizon-12-0\"")
				.contains("sessionStorage.setItem(key")
				.contains("<div hidden data-age=\"2026-10-02T21:15:00Z\"></div>")
				.contains("setAttribute('data-moved'");
	}
}
