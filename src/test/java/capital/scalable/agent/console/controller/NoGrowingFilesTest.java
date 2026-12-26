package capital.scalable.agent.console.controller;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MonitorFixturesIT;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.research.service.ResearchStoreService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("a working day on fixtures leaves no file behind: only the database grows")
class NoGrowingFilesTest extends MonitorFixturesIT {

	@Autowired
	private ReportTools tools;

	@Autowired
	private ReportPagesController pages;

	@Autowired
	private ResearchStoreService research;

	@Test
	@DisplayName("ingest, research runs and every page render write nothing under the output root")
	void nothingIsWritten() throws IOException {
		ingestFixtures();
		this.tools.buildMarketReport(List.of(), List.of(), List.of(), List.of(), "quiet", null);
		this.tools.buildPortfolioReport(null);
		this.tools.buildPnlReport();
		this.tools.buildVolumeReport();
		this.tools.buildProjectionReport(null);
		this.tools.buildEarningsReactionReport();
		for (String page : List.of("portfolio", "pnl", "volume", "cash-flow", "projection", "earnings-reaction", "alerts")) {
			this.pages.document(page);
		}
		this.tools.market(this.research.latest(ResearchKind.MARKET).orElseThrow());
		this.tools.portfolio(this.research.latest(ResearchKind.PORTFOLIO).orElseThrow());

		try (Stream<Path> tree = Files.walk(REPORTS)) {
			assertThat(tree.filter(Files::isRegularFile).toList())
					.as("files under the output root after a working day").isEmpty();
		}
	}
}
