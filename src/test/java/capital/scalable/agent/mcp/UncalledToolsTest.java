package capital.scalable.agent.mcp;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The two advertised tools that no test had ever called.
 *
 * <p>Found by listing every {@code @McpTool} and asking which method any test actually invokes:
 * eleven of thirteen were exercised, and these two were advertised to hosts while their behaviour
 * was checked nowhere. Being enumerated by the safety and feature-surface scans is not the same as
 * being called — those establish that a tool exists and that it is not named after a forbidden verb.
 *
 * <p>{@code run_monitor_cycle} is the manual trigger for a cycle, so a host can ask for one outside
 * the schedule. {@code build_market_report} needs live research and cannot run on fixtures, which
 * makes "it refuses" the only behaviour worth pinning — a tool that fails obscurely instead of
 * saying why is a tool a host will retry.
 */
@SpringBootTest(
		classes = capital.scalable.agent.AgentServerApplication.class,
		webEnvironment = SpringBootTest.WebEnvironment.MOCK,
		properties = {
				"agent.security.token=test-token-that-is-long-enough-32ch",
				"agent.broker.fixtures=tests/fixtures",
				// Enabled on purpose: `MonitorTools` is conditional on it, so the tool cannot be
				// reached with monitoring off. Fixtures make the scheduled cycle harmless.
				"agent.monitor.enabled=true",
				"spring.autoconfigure.exclude="
						+ "org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration,"
						+ "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration",
		})
class UncalledToolsTest {

	@TempDir
	static Path output;

	@DynamicPropertySource
	static void reportDirectory(DynamicPropertyRegistry registry) {
		registry.add("agent.reports.output-dir", () -> output.toString());
	}

	@Autowired
	private MonitorTools monitor;

	@Autowired
	private ReportTools reports;

	@Test
	@DisplayName("a forced cycle runs and reports what it did")
	void forcedCycleRuns() {
		MonitorTools.CycleResult result = this.monitor.runMonitorCycle(true);

		assertThat(result.ran()).isTrue();
		assertThat(result.evaluated()).isPositive();
		// The reason is always stated, so a host never has to infer why a cycle did or did not run.
		assertThat(result.reason()).isNotBlank();
	}

	@Test
	@DisplayName("an unforced cycle outside market hours says why it skipped")
	void unforcedCycleExplainsASkip() {
		// Whether this run is inside market hours depends on when the suite runs, so the
		// assertion is on the invariant rather than on the outcome: a skip is always explained.
		MonitorTools.CycleResult result = this.monitor.runMonitorCycle(false);

		assertThat(result.reason()).isNotBlank();
		if (!result.ran()) {
			assertThat(result.evaluated()).isZero();
		}
	}

	@Test
	@DisplayName("the market report renders from host-supplied research, with no broker of its own")
	void marketReportRendersWhatTheHostGivesIt() {
		// Not a refusal, which is what this test first asserted. Per D9 the split is research to
		// the host and rendering to the server, so this tool needs no live session — the Python
		// original shelled out to a model and this one does not, and that difference is exactly
		// the kind a port silently loses.
		ReportTools.BuiltMarket built = this.reports.buildMarketReport(
				List.of(), List.of(), List.of(), List.of(), "quiet session", List.of(), null);

		assertThat(built.path()).isNotBlank();
		assertThat(Path.of(built.path())).exists();
	}

	@Test
	@DisplayName("an empty market report still renders rather than failing")
	void emptyResearchStillRenders() {
		// A host that finds nothing worth reporting must still get a document, not an error: the
		// absence of news is a legitimate answer and rendering nothing is how it gets said.
		ReportTools.BuiltMarket built = this.reports.buildMarketReport(
				List.of(), List.of(), List.of(), List.of(), "", List.of(), null);

		assertThat(Path.of(built.path())).exists();
	}
}
