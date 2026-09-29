package capital.scalable.agent.reports.service;

import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Supplier;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.reports.model.AlertJournalReport;
import capital.scalable.agent.reports.repository.AlertJournalRepository;

/**
 * Writes the day's alert journal as a report of its own.
 *
 * <p>It used to be rendered inside {@code index.html}, which is rewritten only when a report is
 * written — so the one thing on that page that changes hourly stood still through the trading day.
 *
 * <p>As a report it has its own cron, and the index links it like everything else.
 *
 * <p>Spends no tokens and reads no portfolio: every row is already in the journal, and the only
 * broker call is the session check the badge may not be printed without.
 */
@RequiredArgsConstructor
public class AlertJournalReportService {

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

	private final AlertJournalRepository journal;

	private final ReportArchiveService archive;

	private final ReportRendererService renderer;

	private final Clock clock;

	/**
	 * The session mode as checked, never assumed: the reporting rule is that no report asserts
	 * READ-ONLY without having looked. One {@code sc whoami}, cached, is its whole broker cost.
	 */
	private final Supplier<SessionMode> sessionMode;

	/** Renders today, in the civil zone the journal stamps its days in. */
	public Path write() {
		return write(LocalDate.now(this.clock));
	}

	/**
	 * Rewrites one day's page from the journal as it stands now.
	 *
	 * <p>The whole day every time rather than an append: a section can only be added to the
	 * journal, so re-rendering is both the simplest and the only correct way to catch up.
	 */
	public Path write(LocalDate date) {
		AlertJournalReport report = AlertJournalReport.from(date, LocalDateTime.now(this.clock),
				this.sessionMode.get(), this.journal.forDay(DAY.format(date)));
		return this.archive.write(ReportArchiveService.Kind.ALERTS, date,
				this.renderer.render(report));
	}
}
