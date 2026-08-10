package capital.scalable.agent.reports;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import capital.scalable.agent.engine.WatchBand;
import capital.scalable.agent.schedule.Announcement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The local record of what the agent said, and why.
 *
 * <p>The counterpart to the chat message rather than a copy of it. A Telegram alert crosses a third
 * party, so it carries no euro amount and no share count; this file never leaves the machine, so it
 * carries the whole reading — the quantity, the cost basis, the price, the move and the rule that
 * fired. Losing it would mean the only surviving trace of an alert is the deliberately reduced one.
 *
 * <p>It is also what makes a burst explicable after the fact. Readings are compared against the
 * last completed cycle, so after an outage everything that drifted past its band speaks at once;
 * the note at the head of a resumed section is what distinguishes that from a market event.
 */
public class AlertArchive {

	private static final Logger log = LoggerFactory.getLogger(AlertArchive.class);

	private static final DateTimeFormatter FILE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

	private static final DateTimeFormatter HEADING =
			DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy", Locale.UK);

	private static final DateTimeFormatter SECTION = DateTimeFormatter.ofPattern("HH:mm");

	/** Named once: the index links into it, so a rename here must not leave dead links there. */
	static final String DIRECTORY = "alerts";

	private final Path directory;

	public AlertArchive(Path outputRoot) {
		this.directory = outputRoot.resolve(DIRECTORY);
	}

	/**
	 * Appends one cycle's announcements. Never throws: a journal that cannot be written is worth a
	 * warning, not a failed cycle — the alert has already been delivered by the time this runs, and
	 * failing here would achieve nothing except making the next run look overdue.
	 *
	 * @param sessionMode written once per file, since a day's alerts share it
	 */
	public void append(LocalDateTime when, List<Announcement> announcements,
			List<WatchBand.Move> moves, String currency, String sessionMode, String gapNote) {
		if (announcements.isEmpty() && moves.isEmpty()) {
			return;
		}
		try {
			Files.createDirectories(this.directory);
			Path file = this.directory.resolve(when.format(FILE) + ".md");
			StringBuilder text = new StringBuilder();

			if (Files.notExists(file)) {
				text.append("# Alerts — ").append(when.format(HEADING)).append("\n\n")
						.append("**").append(sessionMode).append("** · agent **MONITOR**")
						.append(" — no orders placed\n\n");
			}
			if (gapNote != null && !gapNote.isBlank()) {
				text.append("> **Resuming after a gap.** ").append(gapNote)
						.append(" Readings below are measured from the last cycle before it, ")
						.append("not from this morning.\n\n");
			}

			text.append("## ").append(when.format(SECTION)).append("\n\n");
			for (Announcement announcement : announcements) {
				text.append("- **").append(announcement.verdict().action()).append("** — ")
						.append(announcement.verdict().name()).append("  \n  ")
						.append(AlertHeadline.of(announcement.verdict(), currency))
						.append('\n');
			}
			if (!announcements.isEmpty()) {
				text.append('\n');
			}
			for (WatchBand.Move move : moves) {
				text.append("- **WATCH** — ").append(move.name()).append("  \n  ")
						.append(WatchHeadline.of(move, currency)).append('\n');
			}
			if (!moves.isEmpty()) {
				text.append('\n');
			}

			Files.writeString(file, text.toString(), StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		}
		catch (IOException | RuntimeException ex) {
			log.warn("Could not write the alert journal ({}). The alerts were still delivered.",
					ex.getMessage());
		}
	}
}
