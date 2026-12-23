package capital.scalable.agent.portfolio.entity;

import java.time.Instant;
import java.time.LocalDate;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One instrument's observed price bar for one civil trading day.
 *
 * <p>The prices are the agent's own observations at the monitor's cadence, not the exchange's
 * official print. {@link #close} is the last price seen inside that day's market session.
 *
 * <p>{@link #high} and {@link #low} are the extremes across the observations that happened: a move
 * beginning and ending between two cycles leaves no trace, so nothing here may be presented as the
 * day's true range.
 *
 * <p>The id is {@code <isin>|<date>}, derived rather than generated, so writing the same day twice
 * is an upsert and one row per instrument per day needs no index to enforce it. The compound index
 * exists for the range reads a window lookup makes.
 *
 * <p>Decimals are {@link Decimal128}, the wire type, for the reason {@code AlertStateEntity} gives:
 * a wrong-typed value fails the load instead of being quietly converted.
 *
 * @param anomaly null on virtually every row — set only when the gap from the previous close
 *     exceeded the configured move and was classified. A property of this one observation, which
 *     is why it lives here rather than in a collection of its own.
 * @param ratio the observed price divided by the previous close, kept alongside the
 *     classification so a later reader can see what the decision was made on.
 */
@Document(collection = PriceHistoryEntity.COLLECTION)
@CompoundIndex(name = "price_history_isin_date", def = "{'isin': 1, 'date': 1}")
public record PriceHistoryEntity(

		/** {@code <isin>|<date>} — see {@link #idFor}. */
		@Id String id,

		String isin,

		LocalDate date,

		/** The first price observed in the session; never overwritten once the day has a row. */
		Decimal128 open,

		Decimal128 high,

		Decimal128 low,

		/** The last price observed inside the session — the day's close, as this agent saw it. */
		Decimal128 close,

		String currency,

		/** When the row was last written, so a stale capture is visible rather than assumed fresh. */
		Instant observedAt,

		String anomaly,

		Decimal128 ratio,

		/**
		 * Where the row came from: null or OBSERVED for a day the monitor watched, CHART for one
		 * seeded from the broker's history.
		 *
		 * <p>Null means observed, so every row written before seeding existed reads correctly
		 * without a migration.
		 */
		String source,

		/**
		 * On the oldest row a seed wrote: the timeframe that produced it.
		 *
		 * <p>Means "a request of this size returned nothing older". Read with the row's date it
		 * says whether the series ran out or the window merely ended.
		 *
		 * <p>Without it, a listing that began in July is re-fetched every tick forever, against a
		 * broker that refuses at about fifty calls a minute.
		 */
		String seededFrom,

		/** When that request was made, so a gap that opened since is asked about again. */
		Instant askedAt) {

	public static final String COLLECTION = "price_history";

	/** The document id a given instrument and day resolve to, on both write and read. */
	public static String idFor(String isin, LocalDate date) {
		return isin + "|" + date;
	}
}
