package capital.scalable.agent.reports.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.reports.entity.AlertJournalEntity;
import capital.scalable.agent.reports.model.AlertJournalReport;
import capital.scalable.agent.reports.model.ReportDocument;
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

	private static ReportDocumentService documents() {
		ReportDocumentService documents = mock(ReportDocumentService.class);
		when(documents.of(any(AlertJournalReport.class))).thenAnswer(call -> new ReportDocument(
				call.<AlertJournalReport>getArgument(0).fired() + " fired", null, List.of(), 25, null));
		return documents;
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
	@DisplayName("today's page is rendered for today's civil date")
	void rendersTodaysPage() {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();
		journal.append(section("2026-08-09T09:57:00", "ServiceNow"));
		AlertJournalReportService service = new AlertJournalReportService(journal,
				documents(), at("2026-08-09T09:00:00Z"), () -> SessionMode.READ_ONLY);

		assertThat(service.document().title()).contains("1 fired");
	}

	@Test
	@DisplayName("only that day's sections reach the page")
	void takesOneDayOnly() {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();
		journal.append(section("2026-08-08T16:00:00", "yesterday"));
		journal.append(section("2026-08-09T09:57:00", "ServiceNow"));
		AlertJournalReportService service = new AlertJournalReportService(journal,
				documents(), at("2026-08-09T09:00:00Z"), () -> SessionMode.READ_ONLY);

		assertThat(service.document(LocalDate.of(2026, 8, 9)).title()).contains("1 fired");
	}

	@Test
	@DisplayName("a second render reads the journal again rather than keeping the first")
	void rendersFreshEachTime() {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();
		journal.append(section("2026-08-09T09:57:00", "ServiceNow"));
		AlertJournalReportService service = new AlertJournalReportService(journal,
				documents(), at("2026-08-09T09:00:00Z"), () -> SessionMode.READ_ONLY);
		service.document();

		journal.append(section("2026-08-09T11:30:00", "Nvidia"));

		assertThat(service.document().title()).contains("2 fired").doesNotContain("1 fired");
	}

	@Test
	@DisplayName("a past day is rendered from that day's rows")
	void aPastDayIsRenderable() {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();
		journal.append(section("2026-08-08T16:00:00", "yesterday"));
		AlertJournalReportService service = new AlertJournalReportService(journal,
				documents(), at("2026-08-09T09:00:00Z"), () -> SessionMode.READ_ONLY);

		assertThat(service.document(LocalDate.of(2026, 8, 8)).title()).contains("1 fired");
	}

	@Test
	@DisplayName("a quiet day still renders its page")
	void quietDayStillRenders() {
		AlertJournalReportService service = new AlertJournalReportService(
				new RecordingAlertJournalRepository(), documents(),
				at("2026-08-09T09:00:00Z"), () -> SessionMode.READ_ONLY);

		// A missing page reads as a monitor that never ran; an empty one says what happened.
		assertThat(service.document().title()).contains("0 fired");
	}
}
