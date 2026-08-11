package capital.scalable.agent.reports.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.VerdictProperties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Filenames are a compatibility surface: both implementations write into the same directory
 * during the parallel run, so a name that differs by a character means two files where the user
 * expects one.
 */
class ReportArchiveTest {

	/** Exactly what tools/generate_agent_yaml.py produces from config/agent.toml. */
	private static final String PORTFOLIO = "yyyyMMdd' - Portfolio Brief.html'";

	private static final String PNL = "yyyyMMdd' - Realized P&L.html'";

	private static final String MARKET = "yyyyMMdd' - Daily Stock Report.html'";

	private static ReportArchive archive(Path root) {
		AgentProperties properties = new AgentProperties(
				new VerdictProperties(null, null, null, null, null, null, null),
				new AgentProperties.MonitorProperties(Duration.ofMinutes(1), Duration.ofDays(90)),
				new AgentProperties.MarketHoursProperties("Europe/Berlin",
						LocalTime.of(7, 30), LocalTime.of(23, 0), List.of()),
				new AgentProperties.WatchProperties(true, new BigDecimal("5"), new BigDecimal("3")),
				new AgentProperties.ReportProperties(root.toString(), PORTFOLIO, PNL, MARKET, 2, false),
				new AgentProperties.UsageProperties(Duration.ofDays(90)));
		return new ReportArchive(properties, root);
	}

	@Test
	@DisplayName("filenames match what the Python system writes, character for character")
	void filenamesMatchPython(@TempDir Path root) {
		// These strings are the observed output of the Python formats for 2026-08-09. A
		// translation bug in the generator shows up here rather than as a mystery duplicate file.
		LocalDate date = LocalDate.of(2026, 8, 9);
		ReportArchive archive = archive(root);

		assertThat(archive.filenameFor(ReportArchive.Kind.PORTFOLIO, date))
				.isEqualTo("20260809 - Portfolio Brief.html");
		assertThat(archive.filenameFor(ReportArchive.Kind.PNL, date))
				.isEqualTo("20260809 - Realized P&L.html");
		assertThat(archive.filenameFor(ReportArchive.Kind.MARKET, date))
				.isEqualTo("20260809 - Daily Stock Report.html");
	}

	@Test
	@DisplayName("dated names sort chronologically as plain text")
	void namesSortChronologically(@TempDir Path root) {
		ReportArchive archive = archive(root);
		String january = archive.filenameFor(ReportArchive.Kind.PORTFOLIO, LocalDate.of(2026, 1, 5));
		String december = archive.filenameFor(ReportArchive.Kind.PORTFOLIO, LocalDate.of(2026, 12, 5));

		assertThat(january).isLessThan(december);
	}

	@Test
	@DisplayName("a written report can be found again")
	void writeThenFind(@TempDir Path root) {
		ReportArchive archive = archive(root);
		Path written = archive.write(ReportArchive.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9), "<html/>");

		assertThat(written).exists();
		assertThat(archive.list(ReportArchive.Kind.PORTFOLIO))
				.first()
				.satisfies(stored ->
						assertThat(stored.name()).isEqualTo("20260809 - Portfolio Brief.html"));
	}

	@Test
	@DisplayName("kinds do not see one another's reports")
	void kindsAreDistinct(@TempDir Path root) throws IOException {
		ReportArchive archive = archive(root);
		archive.write(ReportArchive.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9), "<html/>");
		archive.write(ReportArchive.Kind.PNL, LocalDate.of(2026, 8, 9), "<html/>");

		assertThat(archive.list(ReportArchive.Kind.PORTFOLIO)).hasSize(1);
		assertThat(archive.list(ReportArchive.Kind.PNL)).hasSize(1);
		assertThat(archive.list(ReportArchive.Kind.MARKET)).isEmpty();
		// Two reports and the browsable index, which writing a report regenerates. The index is
		// the one file in the directory that is not a report, and no kind may claim it: MARKET
		// being empty above is what proves the filter is matching on the kind's own literal
		// rather than on "whatever is in here".
		assertThat(Files.list(root)).hasSize(3);
		assertThat(root.resolve("index.html")).exists();
	}

	@Test
	@DisplayName("the newest report is returned first")
	void newestFirst(@TempDir Path root) throws Exception {
		ReportArchive archive = archive(root);
		Path older = archive.write(ReportArchive.Kind.PORTFOLIO, LocalDate.of(2026, 8, 1), "<html/>");
		Files.setLastModifiedTime(older,
				FileTime.fromMillis(System.currentTimeMillis() - 60_000));
		archive.write(ReportArchive.Kind.PORTFOLIO, LocalDate.of(2026, 8, 9), "<html/>");

		// list() returns newest first, which is the property the archive actually guarantees.
		assertThat(archive.list(ReportArchive.Kind.PORTFOLIO))
				.first()
				.satisfies(stored -> assertThat(stored.name()).contains("20260809"));
	}

	@Test
	@DisplayName("an empty or absent directory lists nothing rather than failing")
	void emptyDirectory(@TempDir Path root) {
		assertThat(archive(root).list(ReportArchive.Kind.PORTFOLIO)).isEmpty();
		assertThat(archive(root.resolve("never-created")).list(ReportArchive.Kind.PNL)).isEmpty();
	}

	@Test
	@DisplayName("the literal part of a pattern is what identifies a report kind")
	void literalExtraction() {
		assertThat(ReportArchive.literalOf(PORTFOLIO)).isEqualTo("- Portfolio Brief.html");
		assertThat(ReportArchive.literalOf("yyyyMMdd")).isEmpty();
		// An escaped apostrophe is content, not a delimiter.
		assertThat(ReportArchive.literalOf("yyyy' o''clock'")).isEqualTo("o'clock");
	}
}
