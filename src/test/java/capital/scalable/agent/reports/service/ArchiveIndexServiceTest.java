package capital.scalable.agent.reports.service;

import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.time.ZoneId;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.config.AgentProperties;

import capital.scalable.agent.reports.entity.AlertJournalEntity;
import capital.scalable.agent.reports.repository.RecordingAlertJournalRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The browsable archive page.
 *
 * <p>Kept alongside {@code list_reports} rather than replaced by it: the tool answers the question
 * as data for the agent, the page answers it for a person with a bookmark.
 *
 * <p>The behaviour worth pinning is that writing a report always refreshes the page — an index
 * maintained by convention is one the next writer forgets, and the symptom is a report that
 * exists and cannot be reached.
 */
class ArchiveIndexServiceTest {

	private static AgentProperties.ReportProperties reportProperties() {
		return new AgentProperties.ReportProperties("output",
				"yyyyMMdd' - Portfolio Brief.html'", "yyyyMMdd' - Realized P&L.html'",
				"yyyyMMdd' - Daily Stock Report.html'", 2, Duration.ofDays(365), false);
	}

	private static ReportArchiveService archiveAt(Path root) {
		AgentProperties properties = new AgentProperties(null, null, null, null, null,
				reportProperties(), null);
		return new ReportArchiveService(properties, root, ZoneId.of("Europe/Berlin"));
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
	@DisplayName("the alert journal is rendered into the index, not linked from it")
	void rendersTheAlertJournal(@TempDir Path root) throws Exception {
		// It linked to per-day markdown files. The journal is in the database now, so there is no
		// file to point at — and the page carries the readings themselves instead.
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();
		journal.append(new AlertJournalEntity(null, "2026-08-09",
				LocalDateTime.parse("2026-08-09T09:57:00"), "READ-ONLY", "EUR", null,
				List.of(new AlertJournalEntity.Entry("SELL", "ServiceNow", "up 13.77%"))));

		new ArchiveIndexService(archiveAt(root), ZoneId.systemDefault(), journal).refresh();

		assertThat(Files.readString(root.resolve("index.html")))
				.contains("ServiceNow").contains("up 13.77%").contains("09.08.2026 09:57")
				.doesNotContain("href=\"alerts/");
	}

	@Test
	@DisplayName("an empty archive still produces a page rather than a broken link")
	void emptyArchiveStillRenders(@TempDir Path root) throws Exception {
		new ArchiveIndexService(archiveAt(root), ZoneId.systemDefault(), null).refresh();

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
