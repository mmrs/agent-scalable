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
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** The cash flow page as the reader gets it, asserted on the document rather than the model. */
class CashFlowReportRendererTest extends BaseIT {

	private static final LocalDate TODAY = LocalDate.of(2026, 10, 15);

	@Autowired
	private ReportDocumentService documents;

	/** A rule of its own: the shipped configuration excludes nothing. */
	private final ProjectionCalculatorService projection = new ProjectionCalculatorService(
			new ProjectionProperties(List.of(3), List.of(), List.of("Scalable Broker PRIME*")));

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
	@DisplayName("the page carries no mode badges: the console shows the session")
	void stampsModes() {
		String text = ReportText.of(this.documents.of(report(SessionMode.UNKNOWN, settled(), 0)));

		assertThat(text).doesNotContain("SC SESSION").doesNotContain("AGENT MONITOR");
	}

	@Test
	@DisplayName("the headline carries net, in and out, money out signed before the currency")
	void rendersFigures() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, settled(), 0)));

		// This week is the 1,448.29 deposit and the 309.90 withdrawal.
		assertThat(text).contains("€1,448.29").contains("in €1,448.29").contains("€1,138.39")
				.contains("out -€309.90").contains("History begins 03 Aug 2026.")
				.doesNotContain("Today");
	}

	@Test
	@DisplayName("an Overall card carries the whole history's figures")
	void rendersOverall() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, settled(), 0)));

		// 1,000 + 1,448.29 in, 309.90 out, across three movements.
		assertThat(text).contains("Overall\n€2,138.39\nin €2,448.29\nup\nout -€309.90\ndown\n3 movement(s)");
	}

	@Test
	@DisplayName("each period carries its cumulative net, and the chart plots it in its own panel")
	void rendersTheCumulative() {
		ReportDocument document = this.documents.of(report(SessionMode.READ_ONLY, settled(), 0));

		// October: 1,448.29 - 309.90 = 1,138.39 net, on top of August's 1,000.
		assertThat(ReportText.period(document, "Over time", "month", "2026-10"))
				.containsExactly("1448.29", "-309.90", "1138.39", "2138.39", "2");
		assertThat(ReportText.of(document)).contains("Cumulative net");
	}

	@Test
	@DisplayName("all four groupings are in the document")
	void rendersEveryGrouping() {
		assertThat(ReportText.series(this.documents.of(report(SessionMode.READ_ONLY, settled(), 0)), "Over time")
				.grains()).extracting(ReportDocument.Grain::key).containsExactly("day", "week", "month", "year");
	}

	@Test
	@DisplayName("September, with nothing in it, is a zero row between August and October")
	void rendersTheEmptyMonth() {
		assertThat(ReportText.period(this.documents.of(report(SessionMode.READ_ONLY, settled(), 0)), "Over time",
				"month", "2026-09")).containsExactly("0.00", "0.00", "0.00", "1000.00", "0");
	}

	@Test
	@DisplayName("the movements are listed with the broker's description")
	void listsTheMovements() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, settled(), 0)));

		assertThat(text).contains("Scalable Capital Broker withdrawal").contains("Withdrawal")
				.contains("-€309.90");
	}

	@Test
	@DisplayName("the basis note says the bases agree, or shows an all-statuses line where not")
	void statesTheBasis() {
		String agreed = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, settled(), 0)));
		List<ObservedCashFlow> pending = new ArrayList<>(settled());
		pending.add(movement("d", CashFlowKind.DEPOSIT, "500", "2026-10-15", "CONFIRMED", "",
				"EUR"));
		String split = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, pending, 0)));

		assertThat(agreed).contains("settled and all-status figures agree");
		assertThat(split).contains("confirmed but not yet settled");
	}

	@Test
	@DisplayName("what the projection leaves out is named, with the gap to Overall")
	void reconcilesWithTheProjection() {
		List<ObservedCashFlow> movements = new ArrayList<>(settled());
		movements.add(movement("p", CashFlowKind.DEPOSIT, "4.99", "2026-09-01", "SETTLED",
				"Scalable Broker PRIME bis 26.10.2026", "EUR"));

		String plain = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, settled(), 0)));
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, movements, 0)));

		// Overall 2,143.38 with the 4.99; the projection counts 2,138.39 without it.
		assertThat(plain).doesNotContain("net contribution is");
		assertThat(text).contains("The projection’s net contribution is €2,138.39, €4.99 less "
				+ "than Overall: it leaves out 1 movement(s)")
				.contains("Scalable Broker PRIME bis 26.10.2026").contains("Scalable Broker PRIME*")
				.contains("1 movement(s) not counted").contains("4.99");

		movements.set(movements.size() - 1, movement("p", CashFlowKind.WITHDRAWAL, "-4.99", "2026-09-01", "SETTLED",
				"Scalable Broker PRIME bis 26.10.2026", "EUR"));
		assertThat(ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, movements, 0))))
				.contains("€4.99 more than Overall");

		// The projection counts an unsettled movement, so the gap must stay the exclusion alone.
		movements.add(movement("w", CashFlowKind.WITHDRAWAL, "-500", "2026-10-15", "CONFIRMED", "", "EUR"));
		assertThat(ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, movements, 0))))
				.contains("€4.99 more than Overall with all statuses");
	}

	@Test
	@DisplayName("the foreign-currency notice appears only when something was left out")
	void foreignNoticeFollowsTheCount() {
		assertThat(ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, settled(), 0))))
				.doesNotContain("in another currency");
		assertThat(ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, settled(), 2))))
				.contains("2 movement(s) in another currency are left out");
	}

	@Test
	@DisplayName("nothing stored says so and points at the backfill, with no table")
	void emptyStoreSaysSo() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, List.of(), 0)));

		assertThat(text).contains("No cash movements are stored")
				.contains("portfolio_backfill_cash").doesNotContain("Over time");
	}

	@Test
	@DisplayName("the same report renders identically twice")
	void renderingIsDeterministic() {
		CashFlowReport report = report(SessionMode.READ_ONLY, settled(), 0);

		assertThat(ReportText.of(this.documents.of(report))).isEqualTo(ReportText.of(this.documents.of(report)));
	}
}
