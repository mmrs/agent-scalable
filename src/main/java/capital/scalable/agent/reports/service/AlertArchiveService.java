package capital.scalable.agent.reports.service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.bson.types.Decimal128;

import capital.scalable.agent.engine.model.RunEvidence;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.reports.entity.AlertJournalEntity;
import capital.scalable.agent.reports.repository.AlertJournalRepository;
import capital.scalable.agent.schedule.model.Announcement;

/**
 * The record of what the agent said, and why.
 *
 * <p>The counterpart to the chat message rather than a copy of it. A Telegram alert crosses a third
 * party, so it carries no euro amount and no share count; this carries the whole reading.
 *
 * <p>Kept in the database rather than as a markdown file per day: a file on one machine makes the
 * journal the one piece of the agent's memory a replaced machine loses. The index page renders it.
 */
@Slf4j
@RequiredArgsConstructor
public class AlertArchiveService {

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

	private final AlertJournalRepository journal;

	/**
	 * Stores one cycle's announcements. Never throws: a journal that cannot be written is worth a
	 * warning, not a failed cycle — the alert has already been delivered by the time this runs, and
	 * failing here would achieve nothing except making the next run look overdue.
	 *
	 * @param sessionMode recorded per section, since it can change between cycles
	 */
	public void append(LocalDateTime when, List<Announcement> announcements,
			List<WatchBandService.Move> moves, String currency, String sessionMode, String gapNote) {
		if (announcements.isEmpty() && moves.isEmpty()) {
			return;
		}
		try {
			List<AlertJournalEntity.Entry> entries = new ArrayList<>();
			for (Announcement announcement : announcements) {
				RunEvidence evidence = announcement.runEvidence();
				entries.add(new AlertJournalEntity.Entry(announcement.verdict().action().toString(),
						announcement.verdict().name(),
						AlertHeadlineService.of(announcement.verdict(), currency, evidence),
						Objects.isNull(evidence) ? null : evidence.count(),
						Objects.isNull(evidence) ? null : evidence.rung(),
						Objects.isNull(evidence) ? null : new Decimal128(evidence.gate())));
			}
			for (WatchBandService.Move move : moves) {
				RunEvidence evidence = move.evidence();
				entries.add(new AlertJournalEntity.Entry("WATCH", move.name(),
						WatchHeadlineService.withEvidence(move, currency),
						Objects.isNull(evidence) ? null : evidence.count(),
						Objects.isNull(evidence) ? null : evidence.rung(),
						Objects.isNull(evidence) ? null : new Decimal128(evidence.gate())));
			}
			this.journal.append(new AlertJournalEntity(null, when.format(DAY), when, sessionMode,
					currency, gapNote, entries));
		}
		catch (RuntimeException ex) {
			log.warn("Could not write the alert journal ({}). The alerts were still delivered.",
					ex.getMessage());
		}
	}
}
