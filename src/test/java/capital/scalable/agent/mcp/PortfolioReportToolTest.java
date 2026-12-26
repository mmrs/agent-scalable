package capital.scalable.agent.mcp;

import capital.scalable.agent.reports.ReportText;
import java.nio.file.Path;
import java.util.List;
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.research.entity.ResearchEntity;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import java.util.Map;
import java.time.LocalDate;
import java.time.Instant;
import java.time.Clock;
import java.math.BigDecimal;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.BaseIT;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** The portfolio overview and brief as the server actually builds them, not as hand-made models. */
class PortfolioReportToolTest extends BaseIT {

	@TempDir
	static Path output;

	@DynamicPropertySource
	static void reportDirectory(DynamicPropertyRegistry registry) {
		registry.add("agent.reports.output-dir", () -> output.toString());
	}

	@Autowired
	private ReportTools tools;

	@Autowired
	private capital.scalable.agent.research.service.ResearchStoreService store;

	@Autowired
	private PriceHistoryRepository prices;

	@Autowired
	private Clock clock;

	private String page(java.util.List<ReportTools.Research> research) {
		this.tools.buildPortfolioReport(research);
		return ReportText.of(this.tools.portfolio(this.store.latest(capital.scalable.agent.research.model.ResearchKind.PORTFOLIO).orElseThrow()));
	}

	@BeforeEach
	void storePortfolio() {
		ingestFixtures();
	}

	@Test
	@DisplayName("the overview carries the portfolio's total value, not a blank")
	void carriesTotals() throws Exception {
		// A brief whose headline figure is missing is worse than no brief: it looks complete.
		String html = ReportText.of(this.tools.overview());

		assertThat(html).contains("Total value");
		// The broker's own total, which includes cash — 45,089.60 of securities plus 3,180.22.
		// Recomputing it from holdings alone would publish a different, smaller number.
		assertThat(html).contains("48,269.82");
		assertThat(html).contains("3,180.22");
	}

	@Test
	@DisplayName("the overview renders every holding")
	void rendersHoldings() throws Exception {
		String html = ReportText.of(this.tools.overview());

		assertThat(html).contains("NVIDIA").contains("Vanguard FTSE All-World");
	}

	@Test
	@DisplayName("the configured ceiling on news items is enforced, not requested")
	void newsIsCappedByConfiguration() throws Exception {
		// The research arrives from a model following a skill instruction, and an instruction is not
		// a limit. The previous system had this same setting with nothing enforcing it, so the
		// number in configuration and the number in the brief were unrelated.
		List<ReportTools.Headline> five = IntStream.rangeClosed(1, 5)
				.mapToObj(i -> new ReportTools.Headline("Headline number " + i, "Reuters",
						"https://example.invalid/" + i, null))
				.toList();

		String html = page(List.of(new ReportTools.Research("US0378331005", five, null)));

		assertThat(html).contains("Headline number 1").contains("Headline number 2");
		assertThat(html).doesNotContain("Headline number 3").doesNotContain("Headline number 5");
	}

	private static List<ReportTools.Research> newsOn(String isin) {
		return List.of(new ReportTools.Research(isin,
				List.of(new ReportTools.Headline("Beat estimates", "Reuters", "https://example.invalid/a", null)), null));
	}

	private void close(String isin, String price, LocalDate day) {
		this.prices.seed(isin, Map.of(day, new BigDecimal(price)), "EUR", Instant.now(), "1m");
	}

	@Test
	@DisplayName("a brief is that run's news alone: none of today's account figures are in it")
	void briefIsOnlyItsNews() {
		String text = page(newsOn("US0378331005"));

		assertThat(text).contains("Beat estimates").contains("Reuters").contains("https://example.invalid/a")
				.doesNotContain("Total value").doesNotContain("48,269.82").doesNotContain("Watchlist");
		assertThat(ReportText.of(this.tools.overview())).contains("Watchlist").doesNotContain("Beat estimates");
	}

	@Test
	@DisplayName("a brief keeps the news on a name no longer held, with the move of its own day")
	void briefOutlivesTheHolding() {
		String sold = "ZZ0000000077";
		page(newsOn(sold));
		ResearchEntity stored = this.store.latest(ResearchKind.PORTFOLIO).orElseThrow();
		LocalDate day = LocalDate.parse(stored.day());
		close(sold, "100", day.minusDays(1));
		close(sold, "104", day);
		close(sold, "300", day.plusDays(1));

		assertThat(ReportText.of(this.tools.portfolio(stored))).contains("Beat estimates").contains("+4.00%");
	}

	@Test
	@DisplayName("a day with no stored price says so instead of showing an older day's move")
	void briefWithoutAPriceDay() {
		String quiet = "ZZ0000000078";
		LocalDate today = LocalDate.now(this.clock);
		close(quiet, "100", today.minusDays(4));
		close(quiet, "104", today.minusDays(3));

		assertThat(page(newsOn(quiet))).contains("No price change is known for that day").doesNotContain("4.00%");
	}

	@Test
	@DisplayName("a run that found nothing says so, and one that never searched does not claim it")
	void emptyBrief() {
		assertThat(page(List.of(new ReportTools.Research("US0378331005", List.of(), null))))
				.contains("found no news on your holdings");
		assertThat(page(null)).contains("No research was supplied").doesNotContain("found no news");
	}

	@Test
	@DisplayName("a name sent once per headline is one card, under one cap")
	void oneCardPerName() {
		List<ReportTools.Research> split = IntStream.rangeClosed(1, 3)
				.mapToObj(i -> new ReportTools.Research("US0378331005", List.of(new ReportTools.Headline(
						"Headline number " + i, "Reuters", "https://example.invalid/" + i, null)), null))
				.toList();
		page(split);

		ReportDocument brief = this.tools.portfolio(this.store.latest(ResearchKind.PORTFOLIO).orElseThrow());

		assertThat(brief.blocks()).filteredOn(ReportDocument.Cards.class::isInstance).singleElement()
				.satisfies(cards -> assertThat(((ReportDocument.Cards) cards).cards()).singleElement()
						.satisfies(card -> assertThat(card.links()).hasSize(2)));
	}

	@Test
	@DisplayName("a report date already past when the brief was written is not called the next one")
	void pastReportDateIsDropped() {
		LocalDate today = LocalDate.now(this.clock);

		assertThat(page(List.of(new ReportTools.Research("US0378331005", null, today.minusDays(50).toString()))))
				.doesNotContain("Next report");
		assertThat(page(List.of(new ReportTools.Research("US0378331005", null, today.plusDays(5).toString()))))
				.contains("Next report");
	}

	@Test
	@DisplayName("each item keeps the sentiment it was stored with, and an unknown word is no tag")
	void newsCarriesItsSentiment() {
		page(List.of(new ReportTools.Research("US0378331005", List.of(
				new ReportTools.Headline("Beat estimates", "Reuters", "https://example.invalid/a", "POSITIVE"),
				new ReportTools.Headline("Chief resigns", "Reuters", "https://example.invalid/b", "bullish")), null)));

		ReportDocument brief = this.tools.portfolio(this.store.latest(ResearchKind.PORTFOLIO).orElseThrow());

		assertThat(brief.blocks()).filteredOn(ReportDocument.Cards.class::isInstance).singleElement()
				.satisfies(cards -> assertThat(((ReportDocument.Cards) cards).cards().getFirst().links())
						.extracting(ReportDocument.Link::sentiment)
						.containsExactly(new ReportDocument.Sentiment("Positive", "up"), null));
	}
}
