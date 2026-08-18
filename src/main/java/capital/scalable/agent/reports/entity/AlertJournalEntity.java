package capital.scalable.agent.reports.entity;

import java.time.LocalDateTime;
import java.util.List;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One cycle's worth of what the agent said, and why.
 *
 * <p>The counterpart to the chat message rather than a copy of it. A Telegram alert crosses a third
 * party, so it carries no euro amount and no share count; this carries the whole reading.
 *
 * <p>It was a markdown file per day under {@code output/alerts/}. That made the journal the one
 * piece of the agent's memory that a replaced machine lost, so it moved here with the rest of the
 * state; the index page renders it rather than linking to it.
 *
 * <p>Expires on {@code agent.reports.journal-retention}, a longer window than the transcript's.
 *
 * <p>It is what makes a burst explicable later: readings are compared against the last completed
 * cycle, so after an outage everything that drifted past its band speaks at once, and the gap note
 * is what distinguishes that from a market event.
 */
@Document(collection = AlertJournalEntity.COLLECTION)
public record AlertJournalEntity(

		@Id String id,

		/** The day, as {@code yyyy-MM-dd}, for reading a section back by date. */
		String day,

		/**
		 * When the cycle ran: what everything sorts by, and what the retention window measures.
		 *
		 * <p>One index serves both. It has to be on {@code at} rather than {@code day} because the
		 * index page asks for the most recent sections by time, and an ascending index answers a
		 * descending sort by reading backwards.
		 */
		@Indexed(name = "alert_journal_ttl", expireAfter = "${agent.reports.journal-retention}")
		LocalDateTime at,

		String sessionMode,

		String currency,

		/** Set only when this cycle resumed after a gap, and rendered above the entries. */
		String gapNote,

		List<Entry> entries) {

	public static final String COLLECTION = "alert_journal";

	/**
	 * One line of the journal: what fired, for which instrument, and the reading behind it.
	 *
	 * <p>The three run fields are nullable — an entry alert fires under no streak, and entries
	 * written before ladders existed carry none. {@code gate} is {@link Decimal128} for the same
	 * strict-load reason the alert state gives its values.
	 */
	public record Entry(String kind, String name, String headline,
			Integer runLength, Integer rung, Decimal128 gate) {

		/** Without run evidence — an entry alert, or a line from before ladders existed. */
		public Entry(String kind, String name, String headline) {
			this(kind, name, headline, null, null, null);
		}
	}
}
