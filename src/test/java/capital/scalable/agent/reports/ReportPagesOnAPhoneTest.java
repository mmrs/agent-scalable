package capital.scalable.agent.reports;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** A touch never fires mouseleave, so a hover that closes only on it stays open on a phone. */
@DisplayName("report pages behave on a phone: a tap closes the hover, a reload keeps the view, the theme holds")
class ReportPagesOnAPhoneTest {

	private static final Path TEMPLATES = Path.of("src/main/resources/templates");

	@Test
	@DisplayName("a template with a hover includes the shared dismiss script")
	void hoversCloseOnATapElsewhere() throws IOException {
		List<Path> hovering;
		try (Stream<Path> files = Files.list(TEMPLATES)) {
			hovering = files.filter(path -> path.toString().endsWith(".html"))
					.filter(path -> read(path).contains("\"mouseleave\""))
					.toList();
		}

		assertThat(hovering).as("the scan found the reports with a hover").hasSizeGreaterThanOrEqualTo(4);
		assertThat(hovering).allMatch(path -> read(path).contains("fragments/tooltip :: dismiss"));
	}

	@Test
	@DisplayName("a report with the range filter keeps its grain and range across a reload")
	void rangeSurvivesAReload() throws IOException {
		List<Path> ranged;
		try (Stream<Path> files = Files.list(TEMPLATES)) {
			ranged = files.filter(path -> path.toString().endsWith(".html"))
					.filter(path -> read(path).contains("fragments/range :: controls"))
					.toList();
		}

		assertThat(ranged).as("the scan found the reports with a range").hasSizeGreaterThanOrEqualTo(4);
		assertThat(ranged).allMatch(path -> read(path).contains("ViewMemory.load()")
				&& read(path).contains("ViewMemory.save("));
	}

	@Test
	@DisplayName("every page with a dark look also answers the theme a device chose")
	void darkLooksFollowTheChosenTheme() throws IOException {
		List<Path> dark;
		try (Stream<Path> files = Stream.concat(Files.walk(TEMPLATES),
				Stream.of(Path.of("src/main/java/capital/scalable/agent/reports/service/ArchiveIndexService.java")))) {
			dark = files.filter(path -> path.toString().endsWith(".html") || path.toString().endsWith(".java"))
					.filter(path -> read(path).contains("prefers-color-scheme: dark"))
					.toList();
		}

		assertThat(dark).as("the scan found the dark-styled pages").hasSizeGreaterThanOrEqualTo(9);
		assertThat(dark).allMatch(path -> read(path).contains(":root[data-theme=\"dark\"]")
				&& read(path).contains(":not([data-theme=\"light\"])"));
	}

	private static String read(Path path) {
		try {
			return Files.readString(path);
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
