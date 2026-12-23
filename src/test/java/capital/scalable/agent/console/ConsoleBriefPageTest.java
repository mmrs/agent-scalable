package capital.scalable.agent.console;

import java.util.Map;

import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.research.service.ResearchStoreService;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("a brief's page puts the newest stored run up front and lists every run, failures with their reason")
class ConsoleBriefPageTest extends ConsoleIT {

	@Autowired
	private MongoTemplate mongo;

	@Autowired
	private ResearchStoreService store;

	@BeforeEach
	void seedAndSignIn() throws Exception {
		clear();
		this.store.store(ResearchKind.MARKET, Map.of("sentiment", "calm"), "MONITOR");
		this.store.fail(ResearchKind.MARKET, "the provider's limit is spent", "claude", "sonnet", "low", "MONITOR");
		signIn();
	}

	@AfterEach
	void clear() {
		this.mongo.getCollection("research").deleteMany(new Document());
	}

	@Test
	@DisplayName("every run is one row, the newest good one marked Latest, and a failed run shows why")
	void listsRuns() throws Exception {
		assertThat(get(CONSOLE_PORT, "/console/api/research/market", false).body()).contains("\"path\":null",
				"the provider's limit is spent", "\"path\":\"/console/research/market/").doesNotContain("\"latest\":-1");
	}

	@Test
	@DisplayName("two runs on one day: only the newest is tagged Latest")
	void onlyOneLatest() throws Exception {
		this.store.store(ResearchKind.MARKET, Map.of("sentiment", "second"), "MONITOR");

		assertThat(get(CONSOLE_PORT, "/console/api/research/market", false).body())
				.as("one index, the newest run's").contains("\"latest\":0");
	}

	@Test
	@DisplayName("with nothing stored the page says so instead of failing")
	void empty() throws Exception {
		clear();

		assertThat(get(CONSOLE_PORT, "/console/api/research/portfolio", false).body())
				.contains("\"runs\":[]", "\"latest\":-1");
	}
}
