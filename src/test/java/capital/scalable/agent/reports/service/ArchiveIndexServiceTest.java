package capital.scalable.agent.reports.service;

import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Pattern;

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
 * <p>Kept alongside {@code report_list} rather than replaced by it: the tool answers the question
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
				"yyyyMMdd' - Trading Volume.html'",
				"yyyyMMdd' - Projection.html'",
				"yyyyMMdd' - Cash Flow.html'",
				"yyyyMMdd' - Daily Stock Report.html'",
				"yyyyMMdd' - Alert Journal.html'", "'Earnings Reaction.html'", 2, 25, Duration.ofDays(365));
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
	@DisplayName("past the first page a row is sent hidden, so the list never draws long and then shrinks")
	void laterRowsArriveHidden(@TempDir Path root) throws Exception {
		ReportArchiveService archive = archiveAt(root);
		for (int day = 1; day <= 12; day++) {
			archive.write(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, day), "x");
		}

		String page = Files.readString(root.resolve("index.html"));

		assertThat(page).contains("data-per-page=\"10\"");
		assertThat(page.split("<li class=\"row\" hidden ", -1)).as("two of twelve start hidden").hasSize(3);
		assertThat(page).contains("html:not(.js) li.row[hidden] { display:list-item !important; }");
		assertThat(page).as("fades into a report and back rather than blanking").contains("@view-transition { navigation: auto; }");
	}

	@Test
	@DisplayName("every kind of report is listed under its own heading")
	void listsEveryKind(@TempDir Path root) throws Exception {
		ReportArchiveService archive = archiveAt(root);
		LocalDate day = LocalDate.of(2026, 8, 9);
		archive.write(ReportArchiveService.Kind.PORTFOLIO, day, "x");
		archive.write(ReportArchiveService.Kind.PNL, day, "x");
		archive.write(ReportArchiveService.Kind.MARKET, day, "x");
		archive.write(ReportArchiveService.Kind.ALERTS, day, "x");

		String page = Files.readString(root.resolve("index.html"));

		assertThat(page).contains("Portfolio Brief.html")
				.contains("Realized P&amp;L.html")
				.contains("Daily Stock Report.html")
				.contains("Alert Journal.html");
		// Nothing on the page may be empty here: every kind was written, and a kind silently
		// unlisted is the case that would otherwise go unnoticed.
		assertThat(page).doesNotContain("None yet.");
	}

	@Test
	@DisplayName("the alert journal is linked as a report, never rendered into the page")
	void linksTheAlertJournal(@TempDir Path root) throws Exception {
		// It was inlined here, which tied the freshness of the alert table to the three report
		// crons. It is a report of its own now, on its own cron, and this page only points at it.
		ReportArchiveService archive = archiveAt(root);
		archive.write(ReportArchiveService.Kind.ALERTS, LocalDate.of(2026, 8, 9),
				"<p>ServiceNow up 13.77%</p>");

		String page = Files.readString(root.resolve("index.html"));

		assertThat(page).contains("20260809 - Alert Journal.html")
				.contains("data-kind=\"alerts\"")
				.doesNotContain("ServiceNow")
				.doesNotContain("id=\"alert-list\"");
	}

	@Test
	@DisplayName("every row carries the kind and the text the filter reads")
	void rowsCarryFilterData(@TempDir Path root) throws Exception {
		ReportArchiveService archive = archiveAt(root);
		LocalDate day = LocalDate.of(2026, 8, 9);
		archive.write(ReportArchiveService.Kind.PORTFOLIO, day, "x");
		archive.write(ReportArchiveService.Kind.PNL, day, "x");

		String page = Files.readString(root.resolve("index.html"));

		// The filter and the pager hide rows that are all present in the markup, so a page opened
		// with script refused still lists everything.
		assertThat(page).contains("data-kind=\"brief\"").contains("data-kind=\"pnl\"")
				.contains("data-text=\"09.08.2026 · sun portfolio brief 20260809 - portfolio brief\"")
				.contains("id=\"pager\"").contains("id=\"q\"")
				.contains("data-per-page=\"10\"");
	}

	@Test
	@DisplayName("a row is dated by its filename, not by when the file was last touched")
	void rowsAreDatedByFilename(@TempDir Path root) throws Exception {
		// A brief rendered late on the 9th is still the 9th's brief. Touching the file — a copy, a
		// re-render — must not move the date a reader is scanning for.
		ReportArchiveService archive = archiveAt(root);
		archive.write(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9), "x");
		Files.setLastModifiedTime(
				archive.pathFor(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9)),
				java.nio.file.attribute.FileTime.from(java.time.Instant.parse("2026-09-01T10:00:00Z")));

		new ArchiveIndexService(archive, ZoneId.of("Europe/Berlin")).refresh();

		assertThat(Files.readString(root.resolve("index.html")))
				.contains("<span class=\"when\">09.08.2026 · Sun</span>")
				.doesNotContain("<span class=\"when\">01.09.2026");
	}

	@Test
	@DisplayName("the newest of each kind is linked at the top of the page")
	void newestOfEachKindIsLinkedFirst(@TempDir Path root) throws Exception {
		ReportArchiveService archive = archiveAt(root);
		archive.write(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 8), "x");
		archive.write(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9), "x");

		String page = Files.readString(root.resolve("index.html"));

		assertThat(page.substring(page.indexOf("class=\"jumps"), page.indexOf("id=\"rows")))
				.contains("20260809 - Portfolio Brief.html")
				.doesNotContain("20260808");
	}

	@Test
	@DisplayName("the rolling earnings reaction file is listed beside dated reports")
	void rollingFileIsListed(@TempDir Path root) throws Exception {
		ReportArchiveService archive = archiveAt(root);
		archive.write(ReportArchiveService.Kind.PNL, LocalDate.of(2026, 8, 9), "x");
		archive.write(ReportArchiveService.Kind.EARNINGS_REACTION, LocalDate.of(2026, 8, 9), "x");
		archive.write(ReportArchiveService.Kind.EARNINGS_REACTION, LocalDate.of(2026, 8, 10), "x");

		String page = Files.readString(root.resolve("index.html"));

		LocalDate written = Files.getLastModifiedTime(
						root.resolve("Earnings Reaction/Earnings Reaction.html"))
				.toInstant().atZone(ZoneId.of("Europe/Berlin")).toLocalDate();
		String shown = DateTimeFormatter.ofPattern("dd.MM.yyyy · EEE", Locale.ENGLISH)
				.format(written);

		assertThat(page).contains("href=\"Earnings Reaction/Earnings Reaction.html\"")
				.contains("Realized P&amp;L/20260809 - Realized P&amp;L.html")
				.contains("<span class=\"jump-d\">" + shown + "</span>")
				.contains("<span class=\"tag tag-reaction\">Earnings Reaction</span>"
						+ "<span class=\"when\">" + shown + "</span>")
				.contains(".tag-reaction { --k:var(--k-reaction); }")
				.contains(".jump-reaction { --k:var(--k-reaction); }");
		assertThat(root.resolve("Earnings Reaction")).isDirectoryContaining(
				path -> path.getFileName().toString().equals("Earnings Reaction.html"));
		try (var files = Files.list(root.resolve("Earnings Reaction"))) {
			assertThat(files.count()).isEqualTo(1);
		}
	}

	@Test
	@DisplayName("the cards follow the chosen order, and every kind has a place in it")
	void cardsFollowTheChosenOrder(@TempDir Path root) throws Exception {
		ReportArchiveService archive = archiveAt(root);
		for (ReportArchiveService.Kind kind : ReportArchiveService.Kind.values()) {
			archive.write(kind, LocalDate.of(2026, 8, 9), "x");
		}

		String page = Files.readString(root.resolve("index.html"));
		String cards = page.substring(page.indexOf("class=\"jumps"), page.indexOf("id=\"rows"));

		assertThat(ArchiveIndexService.ORDER)
				.containsExactlyInAnyOrder(ReportArchiveService.Kind.values());
		assertThat(Pattern.compile("jump jump-(\\w+)").matcher(cards).results()
				.map(match -> match.group(1)).toList())
				.containsExactly("pnl", "projection", "brief", "market", "cashflow", "volume",
						"reaction", "alerts");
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
		Path stale = archive.pathFor(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 8));
		Files.delete(stale);

		archive.write(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9), "x");

		assertThat(Files.readString(root.resolve("index.html")))
				.doesNotContain("20260808")
				.contains("20260809");
	}

	@Test
	@DisplayName("each kind is written to its own folder, the index stays at the root and links in")
	void writesEachKindToItsFolder(@TempDir Path root) throws Exception {
		ReportArchiveService archive = archiveAt(root);
		archive.write(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9), "x");
		archive.write(ReportArchiveService.Kind.PNL, LocalDate.of(2026, 8, 9), "x");

		assertThat(root.resolve("Portfolio Brief/20260809 - Portfolio Brief.html")).exists();
		assertThat(root.resolve("Realized P&L/20260809 - Realized P&L.html")).exists();
		assertThat(root.resolve("20260809 - Portfolio Brief.html")).doesNotExist();
		assertThat(Files.readString(root.resolve("index.html")))
				.contains("href=\"Portfolio Brief/20260809 - Portfolio Brief.html\"")
				.contains("href=\"Realized P&amp;L/20260809 - Realized P&amp;L.html\"");
		assertThat(archive.list(ReportArchiveService.Kind.PORTFOLIO)).hasSize(1);
	}

	@Test
	@DisplayName("an index that cannot be written never costs the report")
	void indexFailureDoesNotFailTheReport(@TempDir Path root) throws Exception {
		// A directory where index.html belongs: the rewrite fails on every attempt.
		Files.createDirectories(root.resolve("index.html"));
		ReportArchiveService archive = archiveAt(root);

		assertThatCode(() -> archive.write(ReportArchiveService.Kind.PORTFOLIO,
				LocalDate.of(2026, 8, 9), "<html>brief</html>")).doesNotThrowAnyException();
		assertThat(archive.pathFor(ReportArchiveService.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9)))
				.exists();
	}
}
