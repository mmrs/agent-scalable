package capital.scalable.agent.mcp;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MonitorFixturesIT;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** The on-demand count is built from the stores and writes nothing. */
class EarningsReactionToolTest extends MonitorFixturesIT {

	@Autowired
	private ReportTools reports;

	@Test
	@DisplayName("the tool answers a count, twice the same, and leaves no file behind")
	void countsWithoutWriting() throws Exception {
		ReportTools.BuiltReaction first = this.reports.buildEarningsReactionReport();
		ReportTools.BuiltReaction second = this.reports.buildEarningsReactionReport();

		assertThat(first.unavailable()).isNull();
		assertThat(first.events()).isEqualTo(second.events());
		try (var files = Files.list(REPORTS)) {
			assertThat(files.toList()).isEmpty();
		}
	}
}
