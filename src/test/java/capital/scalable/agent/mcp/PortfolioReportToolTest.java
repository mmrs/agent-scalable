package capital.scalable.agent.mcp;

import capital.scalable.agent.reports.ReportText;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

/** The portfolio brief as the tool actually builds it, not as a hand-made model. */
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

	private String page(java.util.List<ReportTools.Research> research) {
		this.tools.buildPortfolioReport(research);
		return ReportText.of(this.tools.portfolio(this.store.latest(capital.scalable.agent.research.model.ResearchKind.PORTFOLIO).orElseThrow()));
	}

	@BeforeEach
	void storePortfolio() {
		ingestFixtures();
	}

	@Test
	@DisplayName("the brief carries the portfolio's total value, not a blank")
	void carriesTotals() throws Exception {
		// A brief whose headline figure is missing is worse than no brief: it looks complete.
		String html = page(null);

		assertThat(html).contains("Total value");
		// The broker's own total, which includes cash — 45,089.60 of securities plus 3,180.22.
		// Recomputing it from holdings alone would publish a different, smaller number.
		assertThat(html).contains("48,269.82");
		assertThat(html).contains("3,180.22");
	}

	@Test
	@DisplayName("the brief renders every holding")
	void rendersHoldings() throws Exception {
		String html = page(null);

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
						"https://example.invalid/" + i))
				.toList();

		String html = page(List.of(new ReportTools.Research("US0378331005", five, null)));

		assertThat(html).contains("Headline number 1").contains("Headline number 2");
		assertThat(html).doesNotContain("Headline number 3").doesNotContain("Headline number 5");
	}
}
