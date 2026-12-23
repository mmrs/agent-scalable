package capital.scalable.agent.mcp;

import java.util.stream.Stream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.schedule.service.EarningsDigestService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Which of the instruments you follow report earnings on a given day.
 *
 * <p>Holdings and, when {@code agent.earnings.watchlist} is on, watched names — the same set the
 * scheduled digest covers. Holdings-only bounded the market-data calls at the cost of a calendar
 * missing half the list; the rate limit belongs to {@code agent.market.min-request-interval} instead.
 *
 * <p>Two distinctions the previous system was careful about and this keeps. A calendar date says a
 * report is <em>scheduled</em>; only an actual EPS figure says it happened. And the horizon — today
 * or tomorrow — is stated, so an early-warning entry never reads as something that already occurred.
 */
@RequiredArgsConstructor
@Service
public class EarningsTools {

	private final Clock clock;

	private final ZoneId localZone;

	private final EarningsDigestService digest;

	private final AlertDeliveryService delivery;

	/** Bound separately from AgentProperties: watchlist coverage, the horizon, and staleness. */
	private final Supplier<EarningsProperties> earnings;

	/**
	 * The stored calendar — the only source these tools read.
	 *
	 * <p>No provider call on any read path, deliberately. A question used to cost one request per
	 * followed symbol behind a 1100ms pacer — longer than any client waits, so no answer arrived.
	 *
	 * <p>Nor is there a fetch-on-miss fallback: a miss is exactly the cold-calendar case, so it
	 * would fire precisely when it is slowest.
	 */
	private final EarningsCalendarRepository calendar;

	/** The user's today, not UTC's — a company reports on a civil date, and so does the digest. */
	private LocalDate today() {
		return LocalDate.now(this.clock.withZone(this.localZone));
	}

	/**
	 * @param reported false means scheduled but not yet out
	 * @param horizon where the date sits relative to now, so an early warning is never read as
	 *     history and a retained record is never read as an upcoming report
	 * @param epsCurrency what both EPS figures are in — not always the listing's currency; null
	 *     when the provider named none
	 */
	public record EarningsHit(String isin, String name, String ticker, String date,
			String horizon, boolean reported, String epsEstimate, String epsActual,
			String epsCurrency) {
	}

	/**
	 * @param freshness "fresh", "stale" or "cold" — cold is a calendar never swept, and must never
	 *     be read as a calendar with nothing in it
	 * @param refreshedAt when the last full sweep finished, null when cold
	 * @param earliestDateHeld how far back the record reaches, so a bounded record reads as bounded
	 * @param coveredTo the last date the stored horizon can speak for, when the range asked for
	 *     ran past it
	 * @param coveredFrom the first date the record reaches, when the range asked for began before
	 *     it — the past counterpart of {@code coveredTo}, and the difference between "nobody
	 *     reported then" and "we were not yet keeping the answer"
	 * @param uncovered followed symbols the provider refused or did not answer for on the last sweep, so a caller knows
	 *     this list is incomplete rather than complete and empty
	 * @param neverReport followed instruments excluded because they do not report at all — funds.
	 *     Not a gap, and nothing to act on, but named so their absence is visible as a decision
	 */
	public record EarningsReport(boolean available, String reason, String freshness,
			String refreshedAt, String earliestDateHeld, String from, String to, String coveredTo,
			String coveredFrom, List<String> uncovered, List<String> neverReport,
			List<EarningsHit> hits) {
	}

	/**
	 * @param held false when the record does not reach back to this name's last report — which is
	 *     not the same claim as the name never having reported
	 * @param epsCurrency what both EPS figures are in; null when unknown
	 */
	public record LastReport(boolean held, String reason, String symbol, String date,
			String epsEstimate, String epsActual, String epsCurrency, String freshness,
			String refreshedAt, String earliestDateHeld) {

		/** An answer carrying no figures. */
		public LastReport(boolean held, String reason, String symbol, String date,
				String epsEstimate, String epsActual, String freshness, String refreshedAt,
				String earliestDateHeld) {
			this(held, reason, symbol, date, epsEstimate, epsActual, null, freshness, refreshedAt,
					earliestDateHeld);
		}
	}

	@McpTool(name = "earnings_calendar",
			description = "Which followed instruments report earnings over a date range — holdings "
					+ "and, when watchlist coverage is enabled, watched names too. Defaults to "
					+ "today; pass from/to for any span, such as next week. Answered from the "
					+ "agent's stored calendar, so it returns immediately and never waits on the "
					+ "market-data provider. Says whether results are actually out rather than "
					+ "merely scheduled, and always states how fresh the stored calendar is — "
					+ "\"cold\" means it has never been swept, which is not the same as nothing "
					+ "being scheduled.")
	public EarningsReport getEarningsCalendar(
			@McpToolParam(description = "First day of the range, as yyyy-MM-dd. Defaults to today.",
					required = false) String from,
			@McpToolParam(description = "Last day of the range, as yyyy-MM-dd. Defaults to the "
					+ "first day.", required = false) String to,
			@McpToolParam(description = "Deprecated shorthand for a today-through-tomorrow range; "
					+ "prefer from/to.", required = false) Boolean includeTomorrow) {

		LocalDate today = today();
		LocalDate start;
		LocalDate end;
		try {
			start = Objects.isNull(from) || from.isBlank() ? today : LocalDate.parse(from.strip());
			// The old boolean maps onto the range rather than being rejected: the chat model's
			// standing prompt has seen the previous shape, and that failure would land in a reply.
			end = Objects.isNull(to) || to.isBlank()
					? (Boolean.TRUE.equals(includeTomorrow) ? start.plusDays(1) : start)
					: LocalDate.parse(to.strip());
		}
		catch (DateTimeParseException ex) {
			return new EarningsReport(false, "Dates must be yyyy-MM-dd — could not read \""
					+ ex.getParsedString() + "\".", null, null, null, from, to, null, null,
					List.of(), List.of(), List.of());
		}
		if (start.isAfter(end)) {
			return new EarningsReport(false, "The range starts after it ends: " + start + " to "
					+ end + ".", null, null, null, start.toString(), end.toString(), null, null,
					List.of(), List.of(), List.of());
		}

		// One read, passed down. Five separate ones let a sweep land between them and hand back an
		// answer assembled from two markers — old freshness beside new coverage lists.
		Optional<EarningsCalendarRepository.Refresh> marker = this.calendar.readRefresh();
		Freshness freshness = freshness(marker);
		// Bounded by what the last sweep actually SAW, not by the horizon it asked for.
		//
		// The provider stops publishing about nine months out, so treating config as the edge
		// would let months nobody can see into read as "nothing scheduled".
		LocalDate horizonEnd = observedEdge(marker)
				.orElseGet(() -> today.plusDays(this.earnings.get().calendar().horizonDays()));
		LocalDate readTo = end.isAfter(horizonEnd) ? horizonEnd : end;
		String coveredTo = end.isAfter(horizonEnd) ? horizonEnd.toString() : null;

		// The record's own floor. Asking about a week in 2025 must not answer "nothing scheduled"
		// from a store that only began in 2026 — the same conflation coveredTo prevents ahead.
		String earliest = earliestDateHeld();
		String coveredFrom = Objects.nonNull(earliest) && start.isBefore(LocalDate.parse(earliest))
				? earliest : null;

		Optional<Set<String>> followed = followedSymbols(marker);
		List<EarningsHit> hits = new ArrayList<>();
		for (EarningsCalendarRepository.Entry entry : this.calendar.inRange(start, readTo)) {
			// A name that has left the portfolio and the watchlist keeps its stored past, but this
			// tool answers about followed instruments, so it must not be presented as one.
			if (followed.isPresent() && !followed.get().contains(entry.symbol())) {
				continue;
			}
			hits.add(new EarningsHit(entry.isin(), entry.name(), entry.symbol(),
					entry.date().toString(), horizonOf(entry.date(), today), entry.reported(),
					text(entry.epsEstimate()), text(entry.epsActual()), entry.epsCurrency()));
		}

		// Named, not merely omitted. A symbol the provider refused is indistinguishable in the
		// hits from one that was checked and is not reporting, which is the whole reason the day
		// feed was rejected as a source — tolerating a gap obliges us to say where it is.
		List<String> uncovered = uncoveredSymbols(marker);

		return new EarningsReport(true,
				reasonFor(freshness, hits.isEmpty(), start, coveredFrom, coveredTo), freshness.label(),
				freshness.refreshedAt(), earliest, start.toString(), end.toString(), coveredTo,
				coveredFrom, uncovered, neverReportingSymbols(marker), List.copyOf(hits));
	}

	@McpTool(name = "earnings_last_report",
			description = "When a followed instrument last reported earnings, with the EPS actual "
					+ "and estimate recorded against that date. Answered from the agent's stored "
					+ "calendar, which accumulates reporting dates as they pass — so it reaches "
					+ "back only as far as the agent has been running. When it does not reach far "
					+ "enough it says so; that is never a claim that the name has not reported. "
					+ "This is about a COMPANY's earnings, not about the agent's own report files.")
	public LastReport getLastEarningsReport(
			@McpToolParam(description = "Ticker or market-data symbol, e.g. AVGO", required = true)
			String symbol) {

		// One read, passed down. Five separate ones let a sweep land between them and hand back an
		// answer assembled from two markers — old freshness beside new coverage lists.
		Optional<EarningsCalendarRepository.Refresh> marker = this.calendar.readRefresh();
		Freshness freshness = freshness(marker);
		String earliest = earliestDateHeld();
		if (Objects.isNull(symbol) || symbol.isBlank()) {
			return new LastReport(false, "No symbol was given.", symbol, null, null, null,
					freshness.label(), freshness.refreshedAt(), earliest);
		}
		// Asked before the follow list, because it is the better answer whenever both apply: a
		// marker can name a symbol as refused while carrying no swept list at all, and reporting
		// the vaguer of two known facts helps nobody.
		String refused = refusedSymbol(symbol.strip(), marker);
		if (Objects.nonNull(refused)) {
			return new LastReport(false, "The market-data provider refuses \"" + refused
					+ "\" on the current plan, so no earnings data is held for it — this says "
					+ "nothing about whether the company has reported.", refused, null, null, null,
					freshness.label(), freshness.refreshedAt(), earliest);
		}
		if (marker.stream().flatMap(refresh -> refresh.neverReport().stream())
				.anyMatch(symbol.strip()::equalsIgnoreCase)) {
			return new LastReport(false, "\"" + symbol.strip() + "\" is followed but does not report earnings, "
					+ "as a fund does not.", symbol.strip(), null, null, null,
					freshness.label(), freshness.refreshedAt(), earliest);
		}
		Optional<Set<String>> followed = followedSymbols(marker);
		if (followed.isEmpty()) {
			// The follow list is not recorded yet, so whether this name is one of yours is simply
			// unknown. Answering "not a followed instrument" here would be a denial invented from
			// a missing field rather than read from anything.
			return new LastReport(false, "The stored calendar has not recorded which instruments "
					+ "are followed yet, so nothing can be said about " + symbol.strip()
					+ " until the next sweep.", symbol.strip(), null, null, null,
					freshness.label(), freshness.refreshedAt(), earliest);
		}
		String resolved = resolveFollowed(symbol.strip(), followed.get());
		if (Objects.isNull(resolved)) {
			// Not followed is a different answer from never reported, and conflating them would
			// state something about the company that this agent has no basis for.
			return new LastReport(false, "\"" + symbol.strip() + "\" is not a followed instrument, "
					+ "so no earnings history is kept for it.", symbol.strip(), null, null, null,
					freshness.label(), freshness.refreshedAt(), earliest);
		}

		// Through the ISIN, so a symbol corrected at some point still finds everything the
		// instrument accumulated under its previous one.
		Optional<String> isin = this.calendar.isinForSymbol(resolved);
		// Today's entry counts once it states a result: until then the last report is the one before.
		return isin.flatMap(held -> this.calendar.latestOnOrBefore(held, today())
						.filter(entry -> entry.reported() || entry.date().isBefore(today()))
						.or(() -> this.calendar.latestOnOrBefore(held, today().minusDays(1))))
				.map(entry -> new LastReport(true, "ok", resolved, entry.date().toString(),
						text(entry.epsEstimate()), text(entry.epsActual()), entry.epsCurrency(),
						freshness.label(),
						freshness.refreshedAt(), earliest))
				.orElseGet(() -> new LastReport(false, freshness.isCold()
						? "The stored calendar has never been swept, so no reporting date is held "
								+ "for " + resolved + " yet."
						: marker.stream().anyMatch(refresh -> refresh.unreachableSymbols().contains(resolved))
						? "The last sweep got no answer for " + resolved + ", so no reporting date is "
								+ "held for it yet — this says nothing about whether it has reported."
						: "No reporting date for " + resolved + " is held — the record reaches back "
								+ "to " + (Objects.isNull(earliest) ? "nothing yet" : earliest)
								+ ", and its last report is earlier than that.",
						resolved, null, null, null, freshness.label(), freshness.refreshedAt(),
						earliest));
	}

	/** How much the stored calendar can be trusted to say, and since when. */
	private record Freshness(String label, String refreshedAt) {

		boolean isCold() {
			return "cold".equals(this.label);
		}
	}

	private Freshness freshness(Optional<EarningsCalendarRepository.Refresh> marker) {
		return marker
				.map(refresh -> new Freshness(
						Duration.between(refresh.completedAt(), Instant.now(this.clock))
								.compareTo(this.earnings.get().calendar().staleAfter()) > 0
								? "stale" : "fresh",
						refresh.completedAt().toString()))
				.orElseGet(() -> new Freshness("cold", null));
	}

	/**
	 * The sentence a caller reads, which has to keep three states apart.
	 *
	 * <p>Nothing scheduled is an answer. Cold is an admission. Stale is an answer carrying a
	 * warning. Collapsing any pair of them would let the agent state a confident "nothing reports
	 * next week" built from no data at all.
	 */
	private static String reasonFor(Freshness freshness, boolean empty, LocalDate start, String coveredFrom,
			String coveredTo) {
		if (freshness.isCold()) {
			return "The stored calendar has never been swept, so nothing can be said about this "
					+ "range yet — this is not a report that nothing is scheduled.";
		}
		if ("stale".equals(freshness.label())) {
			return "The stored calendar was last swept at " + freshness.refreshedAt()
					+ " and is older than the configured staleness window, so this may be out of "
					+ "date.";
		}
		if (!empty) {
			return "ok";
		}
		// Empty, and the range reaches outside what is held. Saying nothing is scheduled would be
		// a claim about days the store was never able to speak for.
		if (Objects.nonNull(coveredFrom) && Objects.nonNull(coveredTo)) {
			return "Nothing is held for this range: the record runs from " + coveredFrom + " to "
					+ coveredTo + ", and the range asked for reaches outside it at both ends.";
		}
		if (Objects.nonNull(coveredFrom)) {
			return "Nothing is held for the part of this range before " + coveredFrom
					+ ", which is where the record begins — that is not a report that nothing was "
					+ "scheduled then.";
		}
		if (Objects.nonNull(coveredTo) && start.isAfter(LocalDate.parse(coveredTo))) {
			return "The whole range is beyond the stored horizon, which ends on " + coveredTo
					+ ", so nothing can be said about it yet.";
		}
		if (Objects.nonNull(coveredTo)) {
			return "Nothing is scheduled up to " + coveredTo
					+ ", and the rest of the range is beyond the stored horizon.";
		}
		return "No followed instrument is scheduled to report in this range.";
	}

	private String earliestDateHeld() {
		return this.calendar.earliestDateHeld().map(LocalDate::toString).orElse(null);
	}

	private static String horizonOf(LocalDate date, LocalDate today) {
		if (date.isEqual(today)) {
			return "today";
		}
		if (date.isEqual(today.plusDays(1))) {
			return "tomorrow";
		}
		return date.isBefore(today) ? "past" : "upcoming";
	}

	/**
	 * The symbols the last sweep attempted, or empty when no sweep has recorded them.
	 *
	 * <p>Empty is <em>unknown</em>, not <em>nothing</em>: a marker written before this was
	 * recorded carries no list, and reading that as "nothing is followed" would answer every
	 * question with a denial. Callers treat the unknown case by not filtering and not claiming.
	 */
	private Optional<Set<String>> followedSymbols(
			Optional<EarningsCalendarRepository.Refresh> marker) {
		return marker
				.map(EarningsCalendarRepository.Refresh::sweptSymbols)
				.filter(swept -> !swept.isEmpty())
				.map(Set::copyOf);
	}

	/**
	 * The furthest date the last full sweep received, when it recorded one.
	 *
	 * <p>Empty falls back to the configured horizon — a marker written before this was recorded
	 * knows no better, and the configured value is the honest guess until the next sweep.
	 */
	private Optional<LocalDate> observedEdge(Optional<EarningsCalendarRepository.Refresh> marker) {
		return marker
				.map(EarningsCalendarRepository.Refresh::coveredTo)
				.filter(Objects::nonNull);
	}

	/** Symbols the last full sweep got no answer for, so the answers can say where coverage is missing. */
	private List<String> uncoveredSymbols(Optional<EarningsCalendarRepository.Refresh> marker) {
		return marker
				.map(refresh -> Stream.concat(refresh.failedSymbols().stream(),
						refresh.unreachableSymbols().stream()).toList())
				.orElseGet(List::of);
	}

	/** Followed instruments excluded as never reporting, so their absence reads as a decision. */
	private List<String> neverReportingSymbols(
			Optional<EarningsCalendarRepository.Refresh> marker) {
		return marker
				.map(EarningsCalendarRepository.Refresh::neverReport)
				.orElseGet(List::of);
	}

	/** The refused symbol a caller's ticker means, or null when it is not one of them. */
	private String refusedSymbol(String symbol,
			Optional<EarningsCalendarRepository.Refresh> marker) {
		return marker.stream().flatMap(refresh -> refresh.failedSymbols().stream())
				.filter(failed -> failed.equalsIgnoreCase(symbol))
				.findFirst()
				.orElse(null);
	}

	/**
	 * The stored symbol a caller's ticker means, or null when it is not one of ours.
	 *
	 * <p>Matched against the symbols the last sweep attempted, which keeps "we hold no report for
	 * it" apart from "it is not one of yours" without asking the broker — and asking the broker is
	 * exactly what made this tool take thirteen seconds.
	 */
	private String resolveFollowed(String symbol, Set<String> followed) {
		return followed.stream()
				.filter(swept -> swept.equalsIgnoreCase(symbol))
				.findFirst()
				.orElse(null);
	}

	/** What a pushed digest did. */
	public record DigestSent(String horizon, int reporting, int candidates, int sent, int failed,
			String reason) {
	}

	/**
	 * The manual counterpart to the schedule, as {@code monitor_run_cycle} is to the monitor.
	 *
	 * <p>Unlike {@code earnings_calendar} above, this <b>sends</b>: a card per reporter to the
	 * configured chat and the desktop. It exists because the schedule can only answer for the horizon the
	 * clock is currently in, and "what reports tomorrow?" is worth asking before 23:45.
	 */
	@McpTool(name = "earnings_digest_send",
			description = "Pushes the earnings digest to the configured chat now, for today or "
					+ "tomorrow. This SENDS messages — use earnings_calendar to read the same "
					+ "information without delivering anything.")
	public DigestSent sendEarningsDigest(
			@McpToolParam(description = "\"today\" or \"tomorrow\"", required = true)
			String horizon) {

		// Normalised rather than trusted: anything that is not "tomorrow" evaluates today, so a
		// misspelling delivers the conservative answer instead of silently checking the wrong day.
		String when = "tomorrow".equalsIgnoreCase(Objects.isNull(horizon) ? "" : horizon.strip())
				? "tomorrow" : "today";

		EarningsDigestService.Pass pass = this.digest.runOn(today(), when);
		if (!pass.evaluated()) {
			// Nothing was looked up, so "no earnings" would be a claim with nothing behind it.
			return new DigestSent(pass.horizon(), 0, pass.candidates(), 0, 0, pass.reason());
		}
		// An empty pass still sends, matching the schedule: asking for the digest and getting no
		// message back is the same ambiguity as a silent slot.
		AlertDeliveryService.Result result = pass.hits().isEmpty()
				? this.delivery.deliverNoEarnings(pass.horizon(), pass.candidates(), pass.small())
				: this.delivery.deliverEarnings(pass.hits());
		return new DigestSent(pass.horizon(), pass.hits().size(), pass.candidates(),
				result.sent(), result.failed(), pass.reason());
	}

	private static String text(BigDecimal value) {
		return Objects.isNull(value) ? null : value.toPlainString();
	}
}
