package capital.scalable.agent.market.entity;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * When the calendar was last swept in full, and how completely.
 *
 * <p>One document, replaced wholesale. It exists because the rows cannot tell two states apart:
 * a horizon holding no earnings is empty, and so is a calendar never fetched.
 *
 * <p>They must read differently — one is an answer, the other an admission.
 *
 * <p>Only a <em>full</em> sweep writes this. The near refresh checks two or three symbols, and
 * letting it stamp the marker would let a sweep failing for days hide behind it — the calendar
 * reporting a confidence it had not earned.
 *
 * <p>No TTL, and none may be added: an expired marker reads as a calendar that has never been
 * swept, which would turn every answer cold while the rows sat there perfectly good.
 */
@Document(EarningsRefreshEntity.COLLECTION)
public record EarningsRefreshEntity(

		@Id String id,

		/** When the sweep finished — written last, so it always implies its rows are stored. */
		Instant completedAt,

		int symbolsSwept,

		int symbolsFailed,

		/**
		 * Which symbols the provider refused, by name.
		 *
		 * <p>A count alone would hide which coverage is missing. Six symbols answer 403
		 * permanently on the free tier, and a seventh appearing here is how a newly followed name
		 * with no earnings coverage becomes visible rather than being inferred from a silence.
		 */
		List<String> failedSymbols,

		/**
		 * Every symbol the sweep attempted.
		 *
		 * <p>What lets a reader answer "is this name followed at all" without a broker snapshot —
		 * the difference between "we hold no report for it" and "it is not one of yours".
		 */
		List<String> sweptSymbols,

		/**
		 * The furthest reporting date this sweep received.
		 *
		 * <p>Null on a sweep that received none, and on any document written before this was
		 * recorded — both mean the forward edge is unknown rather than zero.
		 */
		LocalDate coveredTo,

		/**
		 * Followed instruments the sweep deliberately left out — funds, which never report.
		 *
		 * <p>Recorded so an excluded name is visible as excluded. One that simply vanished from
		 * the sweep would read as covered and quiet, which is the confusion this store exists to
		 * prevent.
		 */
		List<String> neverReport,

		/**
		 * The swept symbols that were held, the rest being watched.
		 *
		 * <p>Null on a document written before this field, so "not known" never reads as "none held".
		 */
		List<String> heldSymbols,

		/**
		 * Symbols the provider could not be reached for — a timeout, not a refusal.
		 *
		 * <p>Kept apart from {@link #failedSymbols} because the remedy differs: a refused symbol
		 * needs another listing, an unreachable one only the next sweep. Their stored rows stay.
		 */
		List<String> unreachableSymbols) {

	public static final String COLLECTION = "earnings_refresh";

	public static final String CURRENT = "current";

	public static EarningsRefreshEntity current(Instant completedAt, int symbolsSwept,
			List<String> failedSymbols, List<String> sweptSymbols, LocalDate coveredTo,
			List<String> neverReport, List<String> heldSymbols, List<String> unreachableSymbols) {
		return new EarningsRefreshEntity(CURRENT, completedAt, symbolsSwept, failedSymbols.size(),
				List.copyOf(failedSymbols), List.copyOf(sweptSymbols), coveredTo,
				List.copyOf(neverReport),
				Objects.isNull(heldSymbols) ? null : List.copyOf(heldSymbols),
				List.copyOf(unreachableSymbols));
	}
}
