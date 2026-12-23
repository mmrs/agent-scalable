package capital.scalable.agent.reports.service;

import capital.scalable.agent.reports.ReportText;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.reports.model.PortfolioReport;
import capital.scalable.agent.reports.model.UpcomingEarnings;
import capital.scalable.agent.reports.model.ReportFindings;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The rendered brief is what the user actually reads, so these assert on the document rather than
 * on the model that produced it.
 */
class ReportDocumentServiceTest extends BaseIT {

	/** These tests are about other parts of the brief; the columns only need to exist. */
	private static final List<PriceWindow> WINDOWS = PriceWindow.from(List.of(1, 7));

	private static final List<String> DEFAULTS = List.of("D1", "D7");

	@Autowired
	private ReportDocumentService documents;

	private static Verdict verdict(String isin, String name, Action action, String pct, boolean muted) {
		return new Verdict(isin, name, "TST", action, muted,
				new BigDecimal("10"), new BigDecimal("110"), new BigDecimal("100"),
				new BigDecimal("1100"), new BigDecimal("100"), new BigDecimal(pct),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	private static PortfolioReport report(SessionMode mode, ReportFindings findings, boolean omitted) {
		Verdict sell = verdict("US1", "Alpha Corp", Action.SELL, "12.5", false);
		Verdict muted = verdict("US2", "Beta Ltd", Action.SELL, "9.0", true);
		return new PortfolioReport(LocalDate.of(2026, 8, 9), "EUR", mode, "MONITOR",
				new BigDecimal("48269.82"), new BigDecimal("3180.22"),
				new BigDecimal("6226.62"), new BigDecimal("16.02"),
				List.of(sell), List.of(sell, muted),
				List.of("Gamma (US3): 5 units held but the broker reports no price."),
				findings, omitted, LocalTime.of(16, 17), 4,
				new BigDecimal("182.40"), new BigDecimal("0.38"),
				List.of(new WatchItem("US9", "Delta Inc", "DLT",
						new BigDecimal("42.10"), "EUR", false, new BigDecimal("40.00"))),
				Map.of(), WINDOWS, DEFAULTS);
	}

	@Test
	@DisplayName("the brief carries no session or agent badge; it sits inside the console, which shows both")
	void stampsSessionMode() {
		String text = ReportText.of(this.documents.of(report(SessionMode.UNKNOWN, ReportFindings.none(), true)));

		assertThat(text).doesNotContain("SC SESSION").doesNotContain("AGENT MONITOR");
	}

	@Test
	@DisplayName("a read-only session adds no badge either")
	void stampsReadOnly() {
		assertThat(ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, ReportFindings.none(), true))))
				.doesNotContain("SC SESSION READ-ONLY");
	}

	@Test
	@DisplayName("the brief carries the dateline, the day change and the watchlist")
	void rendersTheHeaderAndTheWatchlist() {
		// Three things the port had been missing. The record being right is not enough — each has
		// to reach the document, which is the half a model test cannot see.
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, ReportFindings.none(), true)));

		assertThat(text).contains("2 holdings").doesNotContain("generated").doesNotContain("CLI call");
		assertThat(text).contains("Day change");
		assertThat(text).contains("Watchlist").contains("Delta Inc");
	}

	@Test
	@DisplayName("absent research is stated, not left as an empty section reading as 'no news'")
	void statesOmittedResearch() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, ReportFindings.none(), true)));

		assertThat(text).contains("No research was supplied");
		assertThat(text).contains("figures are complete and unaffected");
	}

	@Test
	@DisplayName("supplied research is rendered with its source")
	void rendersFindings() {
		ReportFindings findings = new ReportFindings(Map.of("US1",
				new ReportFindings.InstrumentFindings(
						List.of(new ReportFindings.NewsItem("Beat estimates", "Reuters",
								"https://example.invalid/a")),
						LocalDate.of(2026, 7, 31), LocalDate.of(2026, 10, 29))));

		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, findings, false)));

		assertThat(text).contains("Beat estimates").contains("Reuters")
				.contains("https://example.invalid/a");
		assertThat(text).doesNotContain("No research was supplied");
	}

	@Test
	@DisplayName("upcoming earnings are listed soonest first, not in holding order")
	void ordersUpcomingEarningsByDate() {
		// Holdings run Alpha then Beta; Beta reports first, so it must lead the calendar.
		ReportFindings findings = new ReportFindings(Map.of(
				"US1", new ReportFindings.InstrumentFindings(List.of(), null, LocalDate.of(2026, 11, 18)),
				"US2", new ReportFindings.InstrumentFindings(List.of(), null, LocalDate.of(2026, 10, 22))));

		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, findings, false)));
		String calendar = text.substring(text.indexOf("Upcoming earnings"));

		assertThat(calendar.indexOf("22 Oct 2026")).isLessThan(calendar.indexOf("18 Nov 2026"));
		assertThat(calendar.indexOf("Beta Ltd")).isLessThan(calendar.indexOf("Alpha Corp"));
	}

	private static PortfolioReport withCalendar(List<UpcomingEarnings> calendar) {
		return withCalendar(calendar, null);
	}

	private static PortfolioReport withCalendar(List<UpcomingEarnings> calendar,
			String caveat) {
		PortfolioReport base = report(SessionMode.READ_ONLY, ReportFindings.none(), true);
		return new PortfolioReport(base.date(), base.currency(), base.sessionMode(),
				base.agentMode(), base.totalValue(), base.cash(), base.unrealisedAbsolute(),
				base.unrealisedPercent(), base.actionable(), base.holdings(), base.issues(),
				base.findings(), base.researchOmitted(), base.generatedAt(), base.brokerCalls(),
				base.dayChangeAbsolute(), base.dayChangePercent(), base.watchlist(), base.prices(),
				base.windows(), base.defaultColumns(), calendar, 21, caveat);
	}

	@Test
	@DisplayName("stored earnings dates render even when research was omitted")
	void rendersTheCalendarWithoutResearch() {
		String text = ReportText.of(this.documents.of(withCalendar(List.of(
				new UpcomingEarnings("US9", "Delta Inc", LocalDate.of(2026, 11, 12),
						ReportTime.AFTER_CLOSE, false)))));
		String calendar = text.substring(text.indexOf("Upcoming earnings"));

		assertThat(calendar).contains("Delta Inc").contains("watched").contains("after close")
				.contains("Thu 12 Nov 2026");
		assertThat(text).contains("No research was supplied");
	}

	@Test
	@DisplayName("a quiet window is said in words, not left as an empty heading")
	void statesAQuietWindow() {
		assertThat(ReportText.of(this.documents.of(withCalendar(List.of()))))
				.contains("No held or watched name reports in the next 21 days");
	}

	@Test
	@DisplayName("an incomplete sweep is never stated as a quiet window")
	void anIncompleteSweepIsNotQuiet() {
		String text = ReportText.of(this.documents.of(withCalendar(List.of(),
				"The last calendar sweep could not read 1 name(s), so their dates may be missing: NVDA.")));

		assertThat(text).doesNotContain("No held or watched name reports")
				.contains("could not read 1 name(s)");
	}

	@Test
	@DisplayName("a muted verdict is shown and marked, never hidden")
	void showsMutedDistinctly() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, ReportFindings.none(), true)));

		// Suppression must not read as a rule that did not fire.
		assertThat(text).contains("Beta Ltd");
		assertThat(text).contains("(muted)");
	}

	@Test
	@DisplayName("unevaluated holdings are reported rather than dropped from the document")
	void reportsIssues() {
		assertThat(ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, ReportFindings.none(), true))))
				.contains("Not evaluated")
				.contains("no price");
	}

	@Test
	@DisplayName("the figures come out of the model, not the template")
	void rendersFigures() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, ReportFindings.none(), true)));

		// The sign, not the code: money is written "€48,269.82" now. Still the model's currency —
		// currencySign() maps it — so what this asserts is unchanged in spirit.
		assertThat(text).contains("48,269.82").contains("Alpha Corp").contains("€");
	}

	@Test
	@DisplayName("the same report renders identically twice")
	void renderingIsDeterministic() {
		PortfolioReport report = report(SessionMode.READ_ONLY, ReportFindings.none(), true);
		assertThat(ReportText.of(this.documents.of(report))).isEqualTo(ReportText.of(this.documents.of(report)));
	}
}
