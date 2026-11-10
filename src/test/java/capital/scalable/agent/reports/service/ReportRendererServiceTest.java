package capital.scalable.agent.reports.service;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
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
class ReportRendererServiceTest extends BaseIT {

	/** These tests are about other parts of the brief; the columns only need to exist. */
	private static final List<PriceWindow> WINDOWS = PriceWindow.from(List.of(1, 7));

	private static final List<String> DEFAULTS = List.of("D1", "D7");

	@Autowired
	private ReportRendererService renderer;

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
	@DisplayName("the session mode is stamped, and UNKNOWN is stamped as UNKNOWN")
	void stampsSessionMode() {
		String html = this.renderer.render(report(SessionMode.UNKNOWN, ReportFindings.none(), true));

		assertThat(html).contains("SC SESSION UNKNOWN");
		assertThat(html).contains("AGENT MONITOR");
		assertThat(html).doesNotContain("SC SESSION READ-ONLY");
	}

	@Test
	@DisplayName("a read-only session is stamped as such")
	void stampsReadOnly() {
		assertThat(this.renderer.render(report(SessionMode.READ_ONLY, ReportFindings.none(), true)))
				.contains("SC SESSION READ-ONLY");
	}

	@Test
	@DisplayName("the brief carries the dateline, the day change and the watchlist")
	void rendersTheHeaderAndTheWatchlist() {
		// Three things the port had been missing. The record being right is not enough — each has
		// to reach the document, which is the half a model test cannot see.
		String html = this.renderer.render(report(SessionMode.READ_ONLY, ReportFindings.none(), true));

		assertThat(html).contains("generated 16:17 · 4 CLI calls");
		assertThat(html).contains("Day change");
		assertThat(html).contains("Watchlist").contains("Delta Inc");
	}

	@Test
	@DisplayName("absent research is stated, not left as an empty section reading as 'no news'")
	void statesOmittedResearch() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, ReportFindings.none(), true));

		assertThat(html).contains("No research was supplied");
		assertThat(html).contains("figures above are complete and unaffected");
	}

	@Test
	@DisplayName("supplied research is rendered with its source")
	void rendersFindings() {
		ReportFindings findings = new ReportFindings(Map.of("US1",
				new ReportFindings.InstrumentFindings(
						List.of(new ReportFindings.NewsItem("Beat estimates", "Reuters",
								"https://example.invalid/a")),
						LocalDate.of(2026, 7, 31), LocalDate.of(2026, 10, 29))));

		String html = this.renderer.render(report(SessionMode.READ_ONLY, findings, false));

		assertThat(html).contains("Beat estimates").contains("Reuters")
				.contains("https://example.invalid/a");
		assertThat(html).doesNotContain("No research was supplied");
	}

	@Test
	@DisplayName("upcoming earnings are listed soonest first, not in holding order")
	void ordersUpcomingEarningsByDate() {
		// Holdings run Alpha then Beta; Beta reports first, so it must lead the calendar.
		ReportFindings findings = new ReportFindings(Map.of(
				"US1", new ReportFindings.InstrumentFindings(List.of(), null, LocalDate.of(2026, 11, 18)),
				"US2", new ReportFindings.InstrumentFindings(List.of(), null, LocalDate.of(2026, 10, 22))));

		String html = this.renderer.render(report(SessionMode.READ_ONLY, findings, false));
		String calendar = html.substring(html.indexOf("Upcoming earnings"));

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
		String html = this.renderer.render(withCalendar(List.of(
				new UpcomingEarnings("US9", "Delta Inc", LocalDate.of(2026, 11, 12),
						ReportTime.AFTER_CLOSE, false))));
		String calendar = html.substring(html.indexOf("Upcoming earnings"), html.indexOf("<h2>News"));

		assertThat(calendar).contains("Delta Inc").contains("watched").contains("after close")
				.contains("Thu 12 Nov 2026");
		assertThat(html).contains("No research was supplied");
	}

	@Test
	@DisplayName("a quiet window is said in words, not left as an empty heading")
	void statesAQuietWindow() {
		assertThat(this.renderer.render(withCalendar(List.of())))
				.contains("No held or watched name reports in the next 21 days");
	}

	@Test
	@DisplayName("an incomplete sweep is never stated as a quiet window")
	void anIncompleteSweepIsNotQuiet() {
		String html = this.renderer.render(withCalendar(List.of(),
				"The last calendar sweep could not read 1 name(s), so their dates may be missing: NVDA."));

		assertThat(html).doesNotContain("No held or watched name reports")
				.contains("could not read 1 name(s)");
	}

	@Test
	@DisplayName("a muted verdict is shown and marked, never hidden")
	void showsMutedDistinctly() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, ReportFindings.none(), true));

		// Suppression must not read as a rule that did not fire.
		assertThat(html).contains("Beta Ltd");
		assertThat(html).contains("(muted)");
	}

	@Test
	@DisplayName("unevaluated holdings are reported rather than dropped from the document")
	void reportsIssues() {
		assertThat(this.renderer.render(report(SessionMode.READ_ONLY, ReportFindings.none(), true)))
				.contains("Not evaluated")
				.contains("no price");
	}

	@Test
	@DisplayName("the figures come out of the model, not the template")
	void rendersFigures() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, ReportFindings.none(), true));

		// The sign, not the code: money is written "€48,269.82" now. Still the model's currency —
		// currencySign() maps it — so what this asserts is unchanged in spirit.
		assertThat(html).contains("48,269.82").contains("Alpha Corp").contains("€");
	}

	@Test
	@DisplayName("a sample is written out so the document can be looked at, not just asserted on")
	void writesASampleForInspection() throws Exception {
		Path out = Path.of(System.getProperty("sample.out", ""));
		if (out.toString().isEmpty()) {
			return;
		}
		ReportFindings findings = new ReportFindings(Map.of("US1",
				new ReportFindings.InstrumentFindings(
						List.of(new ReportFindings.NewsItem("Beat estimates, guided higher",
								"Reuters", "https://example.invalid/a")),
						LocalDate.of(2026, 7, 31), LocalDate.of(2026, 10, 29))));
		Files.writeString(out,
				this.renderer.render(report(SessionMode.UNKNOWN, findings, false)));
	}

	@Test
	@DisplayName("the same report renders identically twice")
	void renderingIsDeterministic() {
		PortfolioReport report = report(SessionMode.READ_ONLY, ReportFindings.none(), true);
		assertThat(this.renderer.render(report)).isEqualTo(this.renderer.render(report));
	}

	@Test
	@DisplayName("a supplied logo is embedded; an absent one leaves no broken image behind")
	void logosAreEmbeddedWhenSupplied() {
		// The cache was complete and wired to nothing, so every brief shipped logo-less while
		// the feature appeared to exist. The data URI is the whole point: the brief is a file,
		// and a file must not depend on a CDN being up to render.
		PortfolioReport report = report(SessionMode.READ_ONLY, ReportFindings.none(), true);
		String uri = "data:image/png;base64,AAAA";

		String with = this.renderer.render(report, Map.of("US1", uri));
		String without = this.renderer.render(report);

		assertThat(with).contains(uri);
		assertThat(without).doesNotContain("data:image").doesNotContain("<img");
	}
}
