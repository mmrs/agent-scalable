package capital.scalable.agent.reports.model;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.reports.entity.AlertJournalEntity;

/**
 * One day of the alert journal, as the page needs it.
 *
 * <p>A rendering of rows the monitor already wrote — nothing here is read from the broker, and no
 * figure is computed. That is why it can run every quarter hour without costing a broker call.
 */
public record AlertJournalReport(LocalDate date, LocalDateTime generatedAt,
		SessionMode sessionMode, String agentMode, List<Section> sections) {

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");

	/**
	 * Always MONITOR, for the reason {@code PortfolioService} gives: no code path in this
	 * application could act on another value.
	 */
	public static final String AGENT_MODE = "MONITOR";

	/** One cycle that spoke, with everything it said. */
	public record Section(LocalDateTime at, String sessionMode, String gapNote,
			List<Entry> entries) {

		public String time() {
			return TIME.format(this.at);
		}

		public int fired() {
			return this.entries.size();
		}
	}

	/** One reading, with the colour its direction is drawn in. */
	public record Entry(String kind, String name, String headline, String tone) {
	}

	public static AlertJournalReport from(LocalDate date, LocalDateTime generatedAt,
			SessionMode sessionMode, List<AlertJournalEntity> sections) {
		return new AlertJournalReport(date, generatedAt, sessionMode, AGENT_MODE, sections.stream()
				.map(AlertJournalReport::section)
				.toList());
	}

	/** The badge text, as the other reports spell it. */
	public String sessionBadge() {
		return this.sessionMode.label();
	}

	private static Section section(AlertJournalEntity entity) {
		return new Section(entity.at(), entity.sessionMode(), entity.gapNote(),
				entity.entries().stream()
						.map(entry -> new Entry(entry.kind(), entry.name(), entry.headline(),
								tone(entry.kind())))
						.toList());
	}

	/** SELL and BUY read as opposite directions, so they are coloured as opposites. */
	static String tone(String kind) {
		String upper = Objects.toString(kind, "").toUpperCase(Locale.ENGLISH);
		if (upper.contains("SELL")) {
			return "sell";
		}
		return upper.contains("BUY") ? "buy" : "flat";
	}

	public boolean isEmpty() {
		return this.sections.isEmpty();
	}

	/** Every reading on the page, which is what the header counts. */
	public int fired() {
		return this.sections.stream().mapToInt(Section::fired).sum();
	}

	/**
	 * When this page was written, which is not always the day it covers.
	 *
	 * <p>The page is rewritten through the day, so the hour is what tells a reader how much of
	 * the day it holds. Rendering an older day names the date too, or the stamp would read as
	 * this morning's.
	 */
	public String dateline() {
		String stamp = TIME.format(this.generatedAt);
		return this.date.equals(this.generatedAt.toLocalDate()) ? "generated " + stamp
				: "generated " + DAY.format(this.generatedAt) + " " + stamp;
	}
}
