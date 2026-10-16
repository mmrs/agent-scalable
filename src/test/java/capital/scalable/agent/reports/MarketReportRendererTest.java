package capital.scalable.agent.reports;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.reports.model.MarketReport;
import capital.scalable.agent.reports.service.ReportRendererService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Nothing in this brief is computed, so what it claims about its own gaps is the whole safeguard.
 */
class MarketReportRendererTest extends BaseIT {

	@Autowired
	private ReportRendererService renderer;

	private static MarketReport empty() {
		return new MarketReport(LocalDate.of(2026, 8, 9), null, null, null, null, null, null, null);
	}

	@Test
	@DisplayName("an empty brief says research was absent, not that markets were quiet")
	void emptyIsHonest() {
		// Those are different claims, and only one of them is true.
		String html = this.renderer.render(empty());

		assertThat(html).contains("No research was supplied");
		assertThat(html).contains("not an absence of market activity");
	}

	@Test
	@DisplayName("supplied sections render with their sources")
	void rendersSections() {
		MarketReport report = new MarketReport(LocalDate.of(2026, 8, 9), null,
				List.of(new MarketReport.IndexLevel("S&P 500", "5,431.20", "+0.8%", "broad US")),
				List.of(new MarketReport.IndexLevel("NVDA", "165.30", "-1.2%", null)),
				List.of(new MarketReport.StoryCard("Fed holds", "Rates unchanged.", "Reuters",
						"https://example.invalid/fed")),
				List.of(), null, List.of());

		String html = this.renderer.render(report);

		assertThat(html).contains("S&amp;P 500").contains("5,431.20").contains("+0.8%");
		assertThat(html).contains("Fed holds").contains("Reuters")
				.contains("https://example.invalid/fed");
	}

	@Test
	@DisplayName("a stale close is flagged rather than presented as live")
	void staleCloseIsFlagged() {
		MarketReport report = new MarketReport(LocalDate.of(2026, 8, 9),
				"Markets were closed; figures are the most recent close.",
				List.of(), List.of(), List.of(), List.of(), null, List.of());

		assertThat(this.renderer.render(report)).contains("most recent close");
	}

	@Test
	@DisplayName("unconfirmed earnings are listed apart from confirmed ones")
	void unconfirmedAreSeparate() {
		// "No confirmed date" and "not reporting" are different claims.
		MarketReport report = new MarketReport(LocalDate.of(2026, 8, 9), null,
				List.of(), List.of(), List.of(), List.of(), null,
				List.of(new MarketReport.EarningsEntry("Apple", "2026-10-29", "AMC", true),
						new MarketReport.EarningsEntry("Shopify", null, null, false)));

		String html = this.renderer.render(report);

		assertThat(html).contains("Apple").contains("29 Oct 2026");
		assertThat(html).contains("not yet confirmed").contains("Shopify");
	}

	@Test
	@DisplayName("unconfirmed earnings alone still render, dated as the brief dates them")
	void unconfirmedAloneRender() {
		// Every reporter of a week once went missing because none of them was confirmed yet.
		MarketReport report = new MarketReport(LocalDate.of(2026, 10, 16), null,
				List.of(), List.of(), List.of(), List.of(), null,
				List.of(new MarketReport.EarningsEntry("IBM", "2026-10-21", null, false)));

		String html = this.renderer.render(report);

		assertThat(html).contains("Upcoming earnings").contains("IBM").contains("21 Oct 2026")
				.contains("not yet confirmed");
	}

	@Test
	@DisplayName("a section with nothing in it is omitted, not rendered empty")
	void emptySectionsAreOmitted() {
		String html = this.renderer.render(new MarketReport(LocalDate.of(2026, 8, 9), null,
				List.of(new MarketReport.IndexLevel("S&P 500", "5,431.20", "+0.8%", null)),
				List.of(), List.of(), List.of(), null, List.of()));

		assertThat(html).contains("Indices");
		assertThat(html).doesNotContain("Sentiment").doesNotContain("Upcoming earnings");
	}

	@Test
	@DisplayName("a negative move is styled as a fall")
	void negativeIsStyled() {
		String html = this.renderer.render(new MarketReport(LocalDate.of(2026, 8, 9), null,
				List.of(new MarketReport.IndexLevel("SOX", "4,102.55", "-2.1%", null)),
				List.of(), List.of(), List.of(), null, List.of()));

		assertThat(html).contains("down").contains("-2.1%");
	}
}
