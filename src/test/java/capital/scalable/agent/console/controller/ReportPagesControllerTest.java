package capital.scalable.agent.console.controller;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.reports.model.ReportDocument;

import capital.scalable.agent.MonitorFixturesIT;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliserService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("each report page is built from the stored data when opened: no broker call, no file")
class ReportPagesControllerTest extends MonitorFixturesIT {

	@Autowired
	private ReportPagesController controller;

	@Autowired
	private ScClient client;

	@Autowired
	private TradeNormaliserService trades;

	private static final List<String> PAGES = List.of("portfolio", "pnl", "volume", "cash-flow", "projection",
			"earnings-reaction", "alerts");

	@Test
	@DisplayName("every report answers a document with something in it, and an unknown name is a 404")
	void everyPageRenders() {
		ingestFixtures();

		for (String page : PAGES) {
			ReportDocument answered = this.controller.document(page);

			assertThat(answered.title()).as(page).isNotBlank();
			assertThat(answered.blocks()).as(page).isNotEmpty();
		}
		assertThatThrownBy(() -> this.controller.document("nonsense"))
				.isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
	}

	@Test
	@DisplayName("opening all of them costs the broker nothing and writes nothing to disk")
	void noBrokerCallAndNoFile() throws IOException {
		ingestFixtures();
		// As in production, where the trades are in the store: a fixture run alone reads recorded
		// envelopes for them, and those count as invocations without being a broker.
		this.trades.readsFixturesWith(null);
		try {
			long before = this.client.invocationCount();

			PAGES.forEach(this.controller::document);

			assertThat(this.client.invocationCount()).isEqualTo(before);
		}
		finally {
			this.trades.readsFixturesWith(this.client);
		}
		try (Stream<?> files = Files.list(REPORTS)) {
			assertThat(files.toList()).as("a page built on request leaves no file").isEmpty();
		}
	}

	@Test
	@DisplayName("the list names every report page and both briefs")
	void listsThem() {
		assertThat(this.controller.data()).extracting(ReportPagesController.Page::path).hasSize(9)
				.contains("/console/reports/portfolio", "/console/reports/pnl", "/console/research/portfolio", "/console/research/market");
	}
}
