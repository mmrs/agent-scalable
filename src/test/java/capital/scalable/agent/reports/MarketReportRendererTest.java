package capital.scalable.agent.reports;

import capital.scalable.agent.reports.model.ReportDocument;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.reports.model.MarketReport;
import capital.scalable.agent.reports.model.UpcomingEarnings;
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Nothing in this brief is computed, so what it claims about its own gaps is the whole safeguard.
 */
class MarketReportRendererTest extends BaseIT {

	@Autowired
	private ReportDocumentService documents;

	private static MarketReport empty() {
		return new MarketReport(LocalDate.of(2026, 8, 9), null, null, null, null, null, null);
	}

	@Test
	@DisplayName("an empty brief says research was absent, not that markets were quiet")
	void emptyIsHonest() {
		// Those are different claims, and only one of them is true.
		String text = ReportText.of(this.documents.of(empty()));

		assertThat(text).contains("No research was supplied");
		assertThat(text).contains("not an absence of market activity");
	}

	@Test
	@DisplayName("supplied sections render with their sources")
	void rendersSections() {
		MarketReport report = new MarketReport(LocalDate.of(2026, 8, 9), null,
				List.of(new MarketReport.IndexLevel("S&P 500", "5,431.20", "+0.8%", "broad US")),
				List.of(new MarketReport.IndexLevel("NVDA", "165.30", "-1.2%", null)),
				List.of(new MarketReport.StoryCard("Fed holds", "Rates unchanged.", "Reuters",
						"https://example.invalid/fed", "negative")),
				List.of(), null);

		String text = ReportText.of(this.documents.of(report));

		assertThat(text).contains("S&P 500").contains("5,431.20").contains("+0.8%");
		assertThat(text).contains("Fed holds").contains("Reuters")
				.contains("https://example.invalid/fed").contains("Negative");
	}

	@Test
	@DisplayName("a stale close is flagged rather than presented as live")
	void staleCloseIsFlagged() {
		MarketReport report = new MarketReport(LocalDate.of(2026, 8, 9),
				"Markets were closed; figures are the most recent close.",
				List.of(), List.of(), List.of(), List.of(), null);

		assertThat(ReportText.of(this.documents.of(report))).contains("most recent close");
	}

	@Test
	@DisplayName("calendar dates name their source and tag watched names; a quiet window is said")
	void calendarDatesRender() {
		MarketReport listed = new MarketReport(LocalDate.of(2026, 11, 10), null, null,
				List.of(), List.of(), List.of(), List.of(), "tone",
				List.of(new UpcomingEarnings("US1", "NVIDIA", LocalDate.of(2026, 11, 17),
								ReportTime.AFTER_CLOSE, true),
						new UpcomingEarnings("US2", "Walmart", LocalDate.of(2026, 11, 19),
								ReportTime.UNKNOWN, false)), 21, null);
		MarketReport quiet = new MarketReport(LocalDate.of(2026, 11, 10), null, null,
				List.of(), List.of(), List.of(), List.of(), "tone", List.of(), 21, null);

		String text = ReportText.of(this.documents.of(listed));
		String section = text.substring(text.indexOf("Upcoming earnings"));
		assertThat(section).contains("NVIDIA").contains("after close").contains("Tue 17 Nov 2026")
				.contains("Walmart").contains("watched")
				.contains("from the stored earnings calendar");
		assertThat(section.indexOf("NVIDIA")).isLessThan(section.indexOf("Walmart"));
		assertThat(ReportText.of(this.documents.of(quiet)))
				.contains("No held or watched name reports in the next 21 days");
	}

	@Test
	@DisplayName("with no stored calendar wired, the brief has no earnings section at all")
	void noCalendarNoSection() {
		assertThat(ReportText.of(this.documents.of(new MarketReport(LocalDate.of(2026, 11, 10), null,
				List.of(), List.of(), List.of(), List.of(), "tone"))))
				.doesNotContain("Upcoming earnings");
	}

	@Test
	@DisplayName("a section with nothing in it is omitted, not rendered empty")
	void emptySectionsAreOmitted() {
		String text = ReportText.of(this.documents.of(new MarketReport(LocalDate.of(2026, 8, 9), null,
				List.of(new MarketReport.IndexLevel("S&P 500", "5,431.20", "+0.8%", null)),
				List.of(), List.of(), List.of(), null)));

		assertThat(text).contains("Indices");
		assertThat(text).doesNotContain("Sentiment").doesNotContain("Upcoming earnings");
	}

	@Test
	@DisplayName("a negative move is styled as a fall")
	void negativeIsStyled() {
		String text = ReportText.of(this.documents.of(new MarketReport(LocalDate.of(2026, 8, 9), null,
				List.of(new MarketReport.IndexLevel("SOX", "4,102.55", "-2.1%", null)),
				List.of(), List.of(), List.of(), null)));

		assertThat(text).contains("down").contains("-2.1%");
	}

	@Test
	@DisplayName("an approximate fall is a fall")
	void approximateFallIsDown() {
		ReportDocument brief = this.documents.of(new MarketReport(LocalDate.of(2026, 12, 22), null,
				List.of(new MarketReport.IndexLevel("Dow", "~49,746", "~-0.1%", null),
						new MarketReport.IndexLevel("DAX", "24,000", "+0.2%", null)),
				List.of(), List.of(), List.of(), null));

		assertThat(brief.blocks()).filteredOn(ReportDocument.Cards.class::isInstance).first()
				.extracting(block -> ((ReportDocument.Cards) block).cards().stream()
						.map(ReportDocument.Card::tone).toList())
				.isEqualTo(List.of("down", "up"));
	}
}
