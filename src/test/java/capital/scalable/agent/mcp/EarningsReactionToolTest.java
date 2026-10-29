package capital.scalable.agent.mcp;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MonitorFixturesIT;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** The on-demand build writes the same one rolling file the 23:05 run does. */
class EarningsReactionToolTest extends MonitorFixturesIT {

	@Autowired
	private ReportTools reports;

	@Test
	@DisplayName("the tool writes the one rolling file, twice into the same file")
	void writesTheRollingFile() throws Exception {
		ReportTools.BuiltReaction first = this.reports.buildEarningsReactionReport();
		ReportTools.BuiltReaction second = this.reports.buildEarningsReactionReport();

		assertThat(first.unavailable()).isNull();
		assertThat(first.path()).isEqualTo(second.path()).endsWith("Earnings Reaction.html");
		assertThat(Files.readString(Path.of(first.path()))).contains("Earnings Reaction")
				.contains("SC SESSION");
		try (var files = Files.list(Path.of(first.path()).getParent())) {
			assertThat(files.count()).isEqualTo(1);
		}
	}
}
