package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.reports.model.PortfolioReport;
import capital.scalable.agent.reports.model.ReportFindings;
import capital.scalable.agent.reports.service.ReportRendererService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Long tables open on a page, and the page is the reader's to leave.
 *
 * <p>What is pinned here is that paging is presentation and nothing else: the server renders every
 * row, and the page a browser shows is cut from rows that are all in the document.
 *
 * <p>A report that dropped rows to shorten itself would read as complete while being a subset,
 * which is the same failure as a figure the page derived for itself.
 */
@DisplayName("report tables page without losing rows")
class ReportTablePagingTest extends BaseIT {

	@Autowired
	private ReportRendererService renderer;

	@Autowired
	private AgentProperties properties;

	private static final List<PriceWindow> WINDOWS = PriceWindow.from(List.of(1, 7));

	/** Enough names that every paged table is past its size, whatever the configured size is. */
	private static final int NAMES = 200;

	private static PnlReport pnl() {
		List<RealizedLedgerService.Sale> sales = new ArrayList<>();
		for (int i = 0; i < NAMES; i++) {
			// Every other name exits at a loss, so the year's losing names are listed too — that
			// table is the one the fragment cannot reach by the sortable rule.
			String proceeds = i % 2 == 0 ? "1200" : "800";
			sales.add(new RealizedLedgerService.Sale(LocalDate.of(2026, 1, 1).plusDays(i),
					"ISIN" + i, "Name " + i, new BigDecimal("10"),
					new BigDecimal(proceeds), new BigDecimal("1000"), null));
		}
		BigDecimal total = sales.stream().map(RealizedLedgerService.Sale::gain)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		return new PnlReport(LocalDate.of(2026, 8, 9), "EUR", SessionMode.READ_ONLY, "MONITOR",
				sales, List.of(), total);
	}

	private static PortfolioReport brief() {
		List<WatchItem> watchlist = new ArrayList<>();
		for (int i = 0; i < NAMES; i++) {
			watchlist.add(new WatchItem("US" + i, "Watched " + i, "W" + i,
					new BigDecimal("42.10"), "EUR", false));
		}
		return new PortfolioReport(LocalDate.of(2026, 8, 22), "EUR", SessionMode.READ_ONLY,
				"MONITOR", new BigDecimal("1000"), new BigDecimal("100"),
				new BigDecimal("50"), new BigDecimal("5"),
				List.of(), List.of(), List.of(), ReportFindings.none(), true,
				LocalTime.NOON, 5, null, null, watchlist,
				Map.of(), WINDOWS, List.of("D1"));
	}

	/** What the inlined fragment parameter renders to. */
	private String renderedSize() {
		return "var SIZE = " + this.properties.reports().tablePageSize() + ";";
	}

	/**
	 * Built by the paging fragment and by nothing else, so its presence is what says the fragment
	 * reached the page. An id or a table class is in the template either way.
	 */
	private static final String BUILDS_THE_PAGER = "state.bar.className = \"pager\"";

	@Test
	@DisplayName("the P&L carries the pager, sized from configuration")
	void pnlIsPaged() {
		String html = this.renderer.render(pnl());

		assertThat(html).contains(BUILDS_THE_PAGER);
		assertThat(html)
				.as("the page size comes from agent.reports.table-page-size, not the template")
				.contains(renderedSize());
		// The fragment pages every sortable table; the current-year losses table sorts too and
		// still names "paged", so it is cut into pages either way.
		assertThat(html).contains("id=\"inst-grid\"").contains("class=\"sortable paged\"");
	}

	@Test
	@DisplayName("the brief carries the pager, sized from configuration")
	void briefIsPaged() {
		String html = this.renderer.render(brief(), Map.of());

		assertThat(html).contains(BUILDS_THE_PAGER);
		assertThat(html).contains(renderedSize());
		assertThat(html).contains("id=\"watch-grid\"");
	}

	@Test
	@DisplayName("paging hides rows, it never drops them")
	void everyRowIsStillInTheDocument() {
		String html = this.renderer.render(brief(), Map.of());

		// The last name would be on the eighth page of a 25-row table. It is in the file either
		// way — the pager cannot be the reason a holding stops being reported.
		assertThat(html).contains("Watched " + (NAMES - 1));
		assertThat(html).contains("Watched 0");
	}

	@Test
	@DisplayName("a re-sort recuts the page rather than leaving the old slice showing")
	void pagerIsWiredToSorting() {
		for (String html : List.of(this.renderer.render(pnl()),
				this.renderer.render(brief(), Map.of()))) {
			// Both halves, and each by a string only its own fragment carries: the call site
			// alone lives in the sorting fragment, so asserting it proves nothing about whether
			// the pager it calls was ever loaded.
			assertThat(html)
					.as("the paging fragment has to be on the page for any of this to run")
					.contains("window.repage = function");
			assertThat(html)
					.as("a sort that left the old page showing would show an arbitrary slice")
					.contains("if (window.repage) window.repage(table, true);");
		}
	}
}
