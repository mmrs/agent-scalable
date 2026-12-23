package capital.scalable.agent.mcp;

import capital.scalable.agent.reports.ReportText;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.reports.service.ReportPageService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** The volume tool against the shipped transaction fixtures, writing to a temporary directory. */
class VolumeToolIntegrationTest extends BaseIT {

	@TempDir
	static Path output;

	@DynamicPropertySource
	static void reportDirectory(DynamicPropertyRegistry registry) {
		registry.add("agent.reports.output-dir", () -> output.toString());
	}

	@Autowired
	private ReportTools tools;

	@Autowired
	private ScClient client;

	@Autowired
	private ReportPageService pages;

	@Test
	@DisplayName("the figures count every settled trade in the fixtures")
	void buildsFromFixtures() {
		ReportTools.BuiltVolume built = this.tools.buildVolumeReport();

		// 18 settled buys and 5 settled sales; the cancelled buy and the pending sale are not trades.
		assertThat(built.trades()).isEqualTo(23);
		// Offline carries no stored tax, so every sale is counted at settled cash and says so.
		assertThat(built.settledOnly()).isEqualTo(5);
		assertThat(built.currency()).isEqualTo("EUR");
	}

	@Test
	@DisplayName("a cancelled order and a pending sale count toward nothing")
	void cancelledAndPendingCountForNothing() throws Exception {
		// July 2026 holds one settled €2,503.99 buy, a cancelled €29,000 buy and a pending
		// €1,354 sale. Only the first is volume.
		assertThat(ReportText.period(this.pages.volumeDocument(), "Over time", "month", "2026-07"))
				.containsExactly("2503.99", "2503.99", "0.00", "1");
	}

	@Test
	@DisplayName("the report costs at most the session check and the offline fixture envelope")
	void readsNoPositions() {
		long before = this.client.invocationCount();

		this.tools.buildVolumeReport();

		assertThat(this.client.invocationCount() - before).isLessThanOrEqualTo(2);
	}
}
