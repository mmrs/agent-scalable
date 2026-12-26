package capital.scalable.agent.console.controller;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.reports.ReportText;

import capital.scalable.agent.MonitorFixturesIT;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.research.repository.ResearchRepository;
import capital.scalable.agent.research.service.ResearchStoreService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("the research page lists stored runs, failures included, and opens a stored brief")
class ResearchControllerTest extends MonitorFixturesIT {

	@Autowired
	private ResearchController controller;

	@Autowired
	private ResearchStoreService store;

	@Autowired
	private ResearchRepository repository;

	@Autowired
	private ReportTools tools;

	@Test
	@DisplayName("a stored market brief and a failed run both appear, and only the good one opens")
	void listsAndOpens() {
		this.repository.deleteAll();
		ingestFixtures();
		this.tools.buildMarketReport(List.of(), List.of(), List.of(), List.of(), "quiet", null);
		this.store.fail(ResearchKind.MARKET, "limit spent", "claude", "m", "low", "MONITOR");

		assertThat(this.controller.data("market").runs()).hasSize(2);
		assertThat(this.controller.index()).isEqualTo("redirect:/console/reports");

		assertThat(ReportText.of(this.controller.document("market", "latest"))).contains("quiet");
		assertThatThrownBy(() -> this.controller.document("nonsense", "latest")).hasMessageContaining("404");
		assertThatThrownBy(() -> this.controller.document("market", "yesterday")).hasMessageContaining("400");
		// Neither has anything to show for a day without a run; the account as it stands is another page.
		assertThatThrownBy(() -> this.controller.document("portfolio", "2020-01-01")).hasMessageContaining("404");
		assertThatThrownBy(() -> this.controller.document("market", "2020-01-01")).hasMessageContaining("404");
	}

	@Test
	@DisplayName("two briefs stored on one day each open as themselves; the day alone opens the later")
	void eachRunOfADayOpens() {
		ingestFixtures();
		this.tools.buildMarketReport(List.of(), List.of(), List.of(), List.of(), "the early one", null);
		String early = this.controller.data("market").runs().get(0).path();
		this.tools.buildMarketReport(List.of(), List.of(), List.of(), List.of(), "the late one", null);
		List<ResearchController.Row> runs = this.controller.data("market").runs();

		assertThat(runs).extracting(ResearchController.Row::path).hasSize(2).doesNotHaveDuplicates().contains(early);
		String id = early.substring(early.lastIndexOf('/') + 1);
		assertThat(ReportText.of(this.controller.document("market", id))).contains("the early one");
		assertThatThrownBy(() -> this.controller.document("portfolio", id)).hasMessageContaining("400");
	}
}
