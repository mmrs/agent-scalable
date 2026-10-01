package capital.scalable.agent.mcp;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.client.ScClient;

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

	@Test
	@DisplayName("the report is written and counts every settled trade in the fixtures")
	void buildsFromFixtures() {
		ReportTools.BuiltVolume built = this.tools.buildVolumeReport();

		assertThat(Path.of(built.path())).exists();
		assertThat(built.path()).endsWith("Trading Volume.html");
		// 18 settled buys and 5 settled sales; the cancelled buy and the pending sale are not trades.
		assertThat(built.trades()).isEqualTo(23);
		// Offline carries no stored tax, so every sale is counted at settled cash and says so.
		assertThat(built.settledOnly()).isEqualTo(5);
		assertThat(built.currency()).isEqualTo("EUR");
	}

	@Test
	@DisplayName("a cancelled order and a pending sale count toward nothing")
	void cancelledAndPendingCountForNothing() throws Exception {
		String html = Files.readString(Path.of(this.tools.buildVolumeReport().path()));

		// July 2026 holds one settled €2,503.99 buy, a cancelled €29,000 buy and a pending
		// €1,354 sale. Only the first is volume.
		assertThat(html).containsPattern(
				"<td>2026-07</td>\\s*<td>2,503.99</td>\\s*<td>2,503.99</td>\\s*<td>0.00</td>"
						+ "\\s*<td>1</td>");
	}

	@Test
	@DisplayName("the report costs at most the session check and the offline fixture envelope")
	void readsNoPositions() {
		long before = this.client.invocationCount();

		this.tools.buildVolumeReport();

		assertThat(this.client.invocationCount() - before).isLessThanOrEqualTo(2);
	}
}
