package capital.scalable.agent.reports.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.config.AgentProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The browsable archive page.
 *
 * <p>Kept alongside {@code list_reports} rather than replaced by it: the tool answers the question
 * as data for the agent, the page answers it for a person with a bookmark. The behaviour worth
 * pinning is that writing a report always refreshes the page — an index maintained by convention
 * is one the next writer forgets, and the symptom is a report that exists and cannot be reached.
 */
class ArchiveIndexServiceTest {

	private static AgentProperties.ReportProperties reportProperties() {
		return new AgentProperties.ReportProperties("output",
				"yyyyMMdd' - Portfolio Brief.html'", "yyyyMMdd' - Realized P&L.html'",
				"yyyyMMdd' - Daily Stock Report.html'", 2, false);
	}

	private static ReportArchiveService archiveAt(Path root) {
		AgentProperties properties = new AgentProperties(null, null, null, null,
				reportProperties(), null);
		return new ReportArchiveService(properties, root);
	}

	@Test
	@DisplayName("writing a report refreshes the index without being asked")
	void writingARefreshesTheIndex(@TempDir Path root) throws Exception {
		ReportArchiveService archive = archiveAt(root);

		archive.write(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9), "<html>brief</html>");

		Path index = root.resolve("index.html");
		assertThat(index).exists();
		assertThat(Files.readString(index))
				.contains("20260809 - Portfolio Brief.html")
				.contains("Briefs &amp; reports");
	}

	@Test
	@DisplayName("every kind of report is listed under its own heading")
	void listsEveryKind(@TempDir Path root) throws Exception {
		ReportArchiveService archive = archiveAt(root);
		LocalDate day = LocalDate.of(2026, 8, 9);
		archive.write(ReportArchiveService.Kind.PORTFOLIO, day, "x");
		archive.write(ReportArchiveService.Kind.PNL, day, "x");
		archive.write(ReportArchiveService.Kind.MARKET, day, "x");

		String page = Files.readString(root.resolve("index.html"));

		assertThat(page).contains("Portfolio Brief.html")
				.contains("Realized P&amp;L.html")
				.contains("Daily Stock Report.html");
		// The alert log legitimately says so — no alert has fired here. The three report sections
		// must not, which is the case that would go unnoticed: a report kind silently unlisted.
		assertThat(page.split("None yet\\.", -1).length - 1)
				.as("only the alert log may be empty in this scenario").isEqualTo(1);
	}

	@Test
	@DisplayName("the alert journal is linked from the index")
	void linksTheAlertJournal(@TempDir Path root) throws Exception {
		Files.createDirectories(root.resolve("alerts"));
		Files.writeString(root.resolve("alerts").resolve("2026-08-09.md"), "# alerts");

		new ArchiveIndexService(archiveAt(root), ZoneId.systemDefault()).refresh();

		assertThat(Files.readString(root.resolve("index.html")))
				.contains("href=\"alerts/2026-08-09.md\"");
	}

	@Test
	@DisplayName("an empty archive still produces a page rather than a broken link")
	void emptyArchiveStillRenders(@TempDir Path root) throws Exception {
		new ArchiveIndexService(archiveAt(root), ZoneId.systemDefault()).refresh();

		assertThat(Files.readString(root.resolve("index.html"))).contains("None yet.");
	}

	@Test
	@DisplayName("a deleted report leaves the index rather than becoming a dead link")
	void regeneratesRatherThanAppends(@TempDir Path root) throws Exception {
		ReportArchiveService archive = archiveAt(root);
		archive.write(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 8), "x");
		Path stale = root.resolve(archive.filenameFor(ReportArchiveService.Kind.PORTFOLIO,
				LocalDate.of(2026, 8, 8)));
		Files.delete(stale);

		archive.write(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9), "x");

		assertThat(Files.readString(root.resolve("index.html")))
				.doesNotContain("20260808")
				.contains("20260809");
	}

	@Test
	@DisplayName("an index that cannot be written never costs the report")
	void indexFailureDoesNotFailTheReport(@TempDir Path root) throws Exception {
		// A directory where index.html belongs: the rewrite fails on every attempt.
		Files.createDirectories(root.resolve("index.html"));
		ReportArchiveService archive = archiveAt(root);

		assertThatCode(() -> archive.write(ReportArchiveService.Kind.PORTFOLIO,
				LocalDate.of(2026, 8, 9), "<html>brief</html>")).doesNotThrowAnyException();
		assertThat(root.resolve(archive.filenameFor(ReportArchiveService.Kind.PORTFOLIO,
				LocalDate.of(2026, 8, 9)))).exists();
	}
}
