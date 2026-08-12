package capital.scalable.agent.reports.service;

import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Fixture runs write beside the real reports, not among them.
 *
 * <p>Ported from the Python agent after the same defect was found there by running the CLI rather
 * than the engine: a brief rendered from fixtures landed in the real output directory under today's
 * date, indistinguishable from the real series apart from having eight holdings instead of
 * twenty-four.
 *
 * <p>The redirection is on the <em>first</em> segment rather than the last, so a nested directory
 * moves with its parent instead of becoming a sibling inside the tree that is scanned. The Python
 * fix got that wrong on the first attempt and left fixture alerts inside the live output folder.
 */
class ReportArchiveFixtureRootTest {

	@Test
	@DisplayName("a live run uses the configured directory unchanged")
	void liveRunIsUnchanged() {
		assertThat(ReportArchiveService.rootFor("output", false)).isEqualTo(Path.of("output"));
		assertThat(ReportArchiveService.rootFor("output/alerts", false)).isEqualTo(Path.of("output/alerts"));
	}

	@Test
	@DisplayName("a fixture run redirects the top segment")
	void fixtureRunRedirectsTheRoot() {
		assertThat(ReportArchiveService.rootFor("output", true)).isEqualTo(Path.of("output.offline"));
	}

	@Test
	@DisplayName("an absolute path stays absolute")
	void absolutePathsKeepTheirRoot() {
		// The bug this replaced a wrong assertion for. Redirecting the leading name segment —
		// correct for the Python agent, which configures both `output` and `output/alerts` —
		// turned "/tmp/run/output" into the relative "tmp.offline/run/output", so a deployment
		// with an absolute report directory wrote under the working directory instead.
		assertThat(ReportArchiveService.rootFor("/tmp/run/output", true))
				.isEqualTo(Path.of("/tmp/run/output.offline"))
				.isAbsolute();
	}

	@Test
	@DisplayName("a relative path stays relative")
	void relativePathsStayRelative() {
		assertThat(ReportArchiveService.rootFor("output", true)).isRelative();
	}

	@Test
	@DisplayName("no fixture path resolves inside the live output tree")
	void fixturePathsEscapeTheLiveTree() {
		Path live = Path.of("output");
		for (String configured : new String[] { "output", "/tmp/run/output", "reports/daily" }) {
			Path offline = ReportArchiveService.rootFor(configured, true);
			assertThat(offline.startsWith(live))
					.as("%s resolves inside the live tree when offline: %s", configured, offline)
					.isFalse();
		}
	}
}
