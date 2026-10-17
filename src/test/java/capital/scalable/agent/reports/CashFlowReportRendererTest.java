package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.service.CashFlowService;
import capital.scalable.agent.cash.service.ProjectionCalculatorService;
import capital.scalable.agent.config.ProjectionProperties;
import capital.scalable.agent.reports.model.CashFlowReport;
import capital.scalable.agent.reports.service.ReportRendererService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** The cash flow page as the reader gets it, asserted on the document rather than the model. */
class CashFlowReportRendererTest extends BaseIT {

	private static final LocalDate TODAY = LocalDate.of(2026, 10, 15);

	@Autowired
	private ReportRendererService renderer;

	/** A rule of its own: the shipped configuration excludes nothing. */
	private final ProjectionCalculatorService projection = new ProjectionCalculatorService(
			new ProjectionProperties(List.of(3), List.of(), List.of("Scalable Broker PRIME*"),
					new ProjectionProperties.Solver(-0.99, 10.0, 1.0e-9, 200)));

	private static ObservedCashFlow movement(String id, CashFlowKind kind, String amount,
			String day, String status, String description, String currency) {
		return new ObservedCashFlow(id, LocalDate.parse(day).atStartOfDay(), kind, status,
				description, currency, new BigDecimal(amount));
	}

	private static List<ObservedCashFlow> settled() {
		return List.of(
				movement("a", CashFlowKind.DEPOSIT, "1000", "2026-08-03", "SETTLED",
						"Sent from Revolut", "EUR"),
				movement("b", CashFlowKind.WITHDRAWAL, "-309.90", "2026-10-14", "SETTLED",
						"Scalable Capital Broker withdrawal", "EUR"),
				movement("c", CashFlowKind.DEPOSIT, "1448.29", "2026-10-15", "SETTLED",
						"Sent from Revolut", "EUR"));
	}

	private CashFlowReport report(SessionMode mode, List<ObservedCashFlow> movements,
			long foreign) {
		List<ObservedCashFlow> cleared = movements.stream()
				.filter(CashFlowService::isSettled).toList();
		CashFlowService.Period history = new CashFlowService.Period(
				LocalDate.of(2026, 8, 3), TODAY, "EUR", CashFlowService.totals(cleared),
				CashFlowService.totals(movements), true,
				movements.isEmpty() ? null : movements.getFirst().at(), movements, foreign);
		return new CashFlowReport(TODAY, LocalTime.of(23, 15), mode, "MONITOR", history,
				this.projection.contribution(movements, foreign, null));
	}

	@Test
	@DisplayName("the session mode and agent mode are stamped, UNKNOWN as UNKNOWN")
	void stampsModes() {
		String html = this.renderer.render(report(SessionMode.UNKNOWN, settled(), 0));

		assertThat(html).contains("SC SESSION UNKNOWN").contains("AGENT MONITOR")
				.doesNotContain("SC SESSION READ-ONLY");
	}

	@Test
	@DisplayName("the headline carries net, in and out, money out signed before the currency")
	void rendersFigures() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, settled(), 0));

		// This week is the 1,448.29 deposit and the 309.90 withdrawal.
		assertThat(html).contains("€1,448.29").contains("in €1,448.29").contains("€1,138.39")
				.contains("out -€309.90").contains("History begins 03 August 2026.")
				.doesNotContain("<div class=\"k\">Today</div>");
	}

	@Test
	@DisplayName("an Overall card carries the whole history's figures")
	void rendersOverall() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, settled(), 0));

		// 1,000 + 1,448.29 in, 309.90 out, across three movements.
		assertThat(html).containsPattern("<div class=\"k\">Overall</div>\\s*"
				+ "<div class=\"v\">€2,138.39</div>\\s*<div class=\"split in\">in €2,448.29</div>\\s*"
				+ "<div class=\"split out\">out -€309.90</div>\\s*<div class=\"split\">3 movement\\(s\\)</div>");
	}

	@Test
	@DisplayName("each period carries its cumulative net, and the chart plots it in its own panel")
	void rendersTheCumulative() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, settled(), 0));

		// October: 1,448.29 - 309.90 = 1,138.39 net, on top of August's 1,000.
		assertThat(html).containsPattern("<td>2026-10</td>\\s*<td>1,448\\.29</td>\\s*"
				+ "<td>-309\\.90</td>\\s*<td>1,138\\.39</td>\\s*<td>2,138\\.39</td>\\s*<td>2</td>")
				.containsPattern("<td>2026-09</td>\\s*<td>0\\.00</td>\\s*<td>0\\.00</td>\\s*"
						+ "<td>0\\.00</td>\\s*<td>1,000\\.00</td>")
				.contains("<polyline class=\"cumline\"").contains(">Cumulative net<");
	}

	@Test
	@DisplayName("the over-time table in a browser is click-sortable, newest period first")
	void sortsOverTime() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, settled(), 0));

		assertThat(html).contains("class=\"sortable periods\" id=\"periodTable\" data-sort=\"0:text:desc\"")
				.contains("<th class=\"sort\" data-type=\"num\">Net</th>");
	}

	@Test
	@DisplayName("all four groupings are rendered, switchable without script, with the chart")
	void rendersEveryGrouping() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, settled(), 0));

		assertThat(html).contains("data-grain=\"day\"").contains("data-grain=\"week\"")
				.contains("data-grain=\"month\"").contains("data-grain=\"year\"")
				.contains("#grain-week:checked~[data-grain=week]{display:block}");
		assertThat(html).contains("<rect class=\"inbar\"").contains("<rect class=\"outbar\"")
				.contains("<polyline class=\"netline\"").contains(">Net</span>");
	}

	@Test
	@DisplayName("September, with nothing in it, is a zero row between August and October")
	void rendersTheEmptyMonth() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, settled(), 0));

		assertThat(html).containsPattern(
				"<td>2026-09</td>\\s*<td>0\\.00</td>\\s*<td>0\\.00</td>\\s*<td>0\\.00</td>\\s*"
						+ "<td>1,000\\.00</td>\\s*<td>0</td>");
	}

	@Test
	@DisplayName("the movements are listed with the broker's description")
	void listsTheMovements() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, settled(), 0));

		assertThat(html).contains("Scalable Capital Broker withdrawal").contains("Withdrawal")
				.contains("data-value=\"-309.90\"");
	}

	@Test
	@DisplayName("the basis note says the bases agree, or shows an all-statuses line where not")
	void statesTheBasis() {
		String agreed = this.renderer.render(report(SessionMode.READ_ONLY, settled(), 0));
		List<ObservedCashFlow> pending = new ArrayList<>(settled());
		pending.add(movement("d", CashFlowKind.DEPOSIT, "500", "2026-10-15", "CONFIRMED", "",
				"EUR"));
		String split = this.renderer.render(report(SessionMode.READ_ONLY, pending, 0));

		// The server's row, not the page script's template for it, which carries the same cell.
		String row = "<tr class=\"basis\">\\s+<td>all statuses</td>";
		assertThat(agreed).contains("settled and all-status figures agree")
				.doesNotContainPattern(row);
		assertThat(split).contains("confirmed but not yet settled").containsPattern(row);
	}

	@Test
	@DisplayName("what the projection leaves out is named, with the gap to Overall")
	void reconcilesWithTheProjection() {
		List<ObservedCashFlow> movements = new ArrayList<>(settled());
		movements.add(movement("p", CashFlowKind.DEPOSIT, "4.99", "2026-09-01", "SETTLED",
				"Scalable Broker PRIME bis 26.10.2026", "EUR"));

		String plain = this.renderer.render(report(SessionMode.READ_ONLY, settled(), 0));
		String html = this.renderer.render(report(SessionMode.READ_ONLY, movements, 0));

		// Overall 2,143.38 with the 4.99; the projection counts 2,138.39 without it.
		assertThat(plain).doesNotContain("net contribution is");
		assertThat(html).contains("The projection’s net contribution is €2,138.39, €4.99 less "
				+ "than Overall: it leaves out 1 movement(s)")
				.contains("<td class=\"text\">Scalable Broker PRIME bis 26.10.2026</td>")
				.contains("<td class=\"text\">Scalable Broker PRIME*</td>")
				// The projection's table, closed until the reader opens it.
				.contains("<details class=\"exclusions\">")
				.contains("<summary>1 movement(s) not counted</summary>")
				.containsPattern("<td>4\\.99</td>\\s*<td class=\"text\">Scalable Broker PRIME bis");
	}

	@Test
	@DisplayName("the foreign-currency notice appears only when something was left out")
	void foreignNoticeFollowsTheCount() {
		assertThat(this.renderer.render(report(SessionMode.READ_ONLY, settled(), 0)))
				.doesNotContain("in another currency");
		assertThat(this.renderer.render(report(SessionMode.READ_ONLY, settled(), 2)))
				.contains("2 movement(s) in another currency are left out");
	}

	@Test
	@DisplayName("nothing stored says so and points at the backfill, with no table")
	void emptyStoreSaysSo() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, List.of(), 0));

		assertThat(html).contains("No cash movements are stored")
				.contains("portfolio_backfill_cash").doesNotContain("data-grain=\"month\"");
	}

	@Test
	@DisplayName("the same report renders identically twice")
	void renderingIsDeterministic() {
		CashFlowReport report = report(SessionMode.READ_ONLY, settled(), 0);

		assertThat(this.renderer.render(report)).isEqualTo(this.renderer.render(report));
	}
}
