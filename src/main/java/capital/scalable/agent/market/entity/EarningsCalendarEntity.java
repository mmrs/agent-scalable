package capital.scalable.agent.market.entity;

import java.time.Instant;
import java.time.LocalDate;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One reporting date the provider holds for one symbol, as it stood when last fetched.
 *
 * <p>The id is the symbol and the date together: the provider supplies none of its own, and the
 * pair is what identifies the row, so re-fetching a date upserts rather than duplicating.
 *
 * <p>Two adjacent dates for one company are therefore two keys, and neither has to be chosen.
 *
 * <p>Decimals are {@link Decimal128}, the wire type, for the reason {@code AlertStateEntity}
 * gives: a wrong-typed value fails the load instead of being quietly converted.
 *
 * <p>A TTL, unlike {@code AlertStateEntity} and {@code ExtremeStateEntity}: this is history in
 * the sense {@code AlertJournalEntity} is, where losing a row loses record, not behaviour.
 *
 * <p>It expires from {@link #date} rather than {@link #fetchedAt}, so a row goes the retention
 * window after the date it describes — and one still ahead of its date is never removed for age.
 *
 * <p>Like the alert journal's, the window is baked into a live index — changing
 * {@code agent.earnings.calendar.retention} later needs a new {@code M00N} migration, since a
 * live index cannot be re-created with different options.
 */
@Document(EarningsCalendarEntity.COLLECTION)
public record EarningsCalendarEntity(

		@Id String id,

		String symbol,

		/** The instrument this symbol belongs to, stored so a reader never re-resolves it. */
		String isin,

		String name,

		/**
		 * The date the provider says results are published on.
		 *
		 * <p>Indexed for the range read as well as the expiry — one index answers both, since a
		 * TTL index is an ordinary single-field index that Mongo also reaps from.
		 */
		@Indexed(name = "earnings_calendar_ttl",
				expireAfter = "${agent.earnings.calendar.retention}")
		LocalDate date,

		Decimal128 epsEstimate,

		/** Null until the provider publishes it, which happens after the date, never with it. */
		Decimal128 epsActual,

		/** A {@code ReportTime} name; null on every row written before the field existed. */
		String reportTime,

		/** The currency both EPS figures are in; null when unknown or written before the field. */
		String epsCurrency,

		/** When this row was last written, so an answer can say how old what it read is. */
		Instant fetchedAt) {

	public static final String COLLECTION = "earnings_calendar";

	/** The natural key, as one string. The separator cannot occur in a date. */
	public static String idOf(String symbol, LocalDate date) {
		return symbol + "|" + date;
	}

	public static EarningsCalendarEntity of(String symbol, String isin, String name, LocalDate date,
			Decimal128 epsEstimate, Decimal128 epsActual, String reportTime, String epsCurrency,
			Instant fetchedAt) {
		return new EarningsCalendarEntity(idOf(symbol, date), symbol, isin, name, date, epsEstimate,
				epsActual, reportTime, epsCurrency, fetchedAt);
	}
}
