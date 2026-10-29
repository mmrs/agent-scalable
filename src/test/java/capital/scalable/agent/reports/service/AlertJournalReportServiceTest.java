package capital.scalable.agent.reports.service;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.reports.entity.AlertJournalEntity;
import capital.scalable.agent.reports.model.AlertJournalReport;
import capital.scalable.agent.reports.repository.RecordingAlertJournalRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The journal's own report: which day it writes, and that it rewrites rather than appends.
 *
 * <p>The rendering itself is asserted in {@code AlertJournalReportTest}, against the real engine.
 */
class AlertJournalReportServiceTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static ReportArchiveService archiveAt(Path root) {
		AgentProperties properties = new AgentProperties(
				new VerdictProperties(null, null, null, null),
				new AgentProperties.MonitorProperties(Duration.ofMinutes(1), Duration.ofMinutes(15)),
				new AgentProperties.MarketHoursProperties("Europe/Berlin",
						LocalTime.of(6, 0), LocalTime.of(23, 0), List.of()), null,
				new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")),
						List.of(new BigDecimal("3")), new BigDecimal("40")),
				new AgentProperties.ReportProperties(root.toString(),
						"yyyyMMdd' - Portfolio Brief.html'", "yyyyMMdd' - Realized P&L.html'",
						"yyyyMMdd' - Trading Volume.html'",
						"yyyyMMdd' - Projection.html'",
						"yyyyMMdd' - Cash Flow.html'",
						"yyyyMMdd' - Daily Stock Report.html'",
						"yyyyMMdd' - Alert Journal.html'", "'Earnings Reaction.html'", 2, 25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90)));
		return new ReportArchiveService(properties, root, BERLIN);
	}

	private static ReportRendererService renderer() {
		ReportRendererService renderer = mock(ReportRendererService.class);
		when(renderer.render(any(AlertJournalReport.class)))
				.thenAnswer(call -> "<html>" + call.<AlertJournalReport>getArgument(0).fired()
						+ " fired</html>");
		return renderer;
	}

	private static AlertJournalEntity section(String at, String name) {
		return new AlertJournalEntity(null, at.substring(0, 10), LocalDateTime.parse(at),
				"READ-ONLY", "EUR", null,
				List.of(new AlertJournalEntity.Entry("SELL", name, "up 13.77%")));
	}

	/** 11:00 Berlin on the 9th, which is 09:00 UTC — the clock bean's zone is not the civil one. */
	private static Clock at(String instant) {
		return Clock.fixed(Instant.parse(instant), BERLIN);
	}

	@Test
	@DisplayName("today's page is written under today's civil date")
	void writesTodaysPage(@TempDir Path root) throws Exception {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();
		journal.append(section("2026-08-09T09:57:00", "ServiceNow"));
		AlertJournalReportService service = new AlertJournalReportService(journal, archiveAt(root),
				renderer(), at("2026-08-09T09:00:00Z"), () -> SessionMode.READ_ONLY);

		Path written = service.write();

		assertThat(written.getFileName().toString()).isEqualTo("20260809 - Alert Journal.html");
		assertThat(Files.readString(written)).contains("1 fired");
	}

	@Test
	@DisplayName("only that day's sections reach the page")
	void takesOneDayOnly(@TempDir Path root) throws Exception {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();
		journal.append(section("2026-08-08T16:00:00", "yesterday"));
		journal.append(section("2026-08-09T09:57:00", "ServiceNow"));
		AlertJournalReportService service = new AlertJournalReportService(journal, archiveAt(root),
				renderer(), at("2026-08-09T09:00:00Z"), () -> SessionMode.READ_ONLY);

		assertThat(Files.readString(service.write(LocalDate.of(2026, 8, 9)))).contains("1 fired");
	}

	@Test
	@DisplayName("a second run rewrites the day rather than appending to it")
	void rewritesRatherThanAppends(@TempDir Path root) throws Exception {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();
		journal.append(section("2026-08-09T09:57:00", "ServiceNow"));
		AlertJournalReportService service = new AlertJournalReportService(journal, archiveAt(root),
				renderer(), at("2026-08-09T09:00:00Z"), () -> SessionMode.READ_ONLY);
		service.write();

		// The half-hourly run is what catches up; a section can only be added to the journal.
		journal.append(section("2026-08-09T11:30:00", "Nvidia"));
		Path written = service.write();

		assertThat(Files.readString(written)).contains("2 fired").doesNotContain("1 fired");
	}

	@Test
	@DisplayName("a past day is rendered from that day's rows, stamped with when it was written")
	void aPastDayIsRenderable(@TempDir Path root) throws Exception {
		// Nothing calls this yet; it is what a catch-up would use, and it must not date the page
		// by the day it covers.
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();
		journal.append(section("2026-08-08T16:00:00", "yesterday"));
		AlertJournalReportService service = new AlertJournalReportService(journal, archiveAt(root),
				renderer(), at("2026-08-09T09:00:00Z"), () -> SessionMode.READ_ONLY);

		Path written = service.write(LocalDate.of(2026, 8, 8));

		assertThat(written.getFileName().toString()).isEqualTo("20260808 - Alert Journal.html");
		assertThat(Files.readString(written)).contains("1 fired");
	}

	@Test
	@DisplayName("a quiet day still writes its page")
	void quietDayStillWrites(@TempDir Path root) throws Exception {
		AlertJournalReportService service = new AlertJournalReportService(
				new RecordingAlertJournalRepository(), archiveAt(root), renderer(),
				at("2026-08-09T09:00:00Z"), () -> SessionMode.READ_ONLY);

		// A missing page reads as a monitor that never ran; an empty one says what happened.
		assertThat(Files.readString(service.write())).contains("0 fired");
	}
}
