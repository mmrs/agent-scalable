package capital.scalable.agent.market.service;

import java.util.Map;
import java.util.HashMap;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.market.exception.MarketDataException;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.repository.EarningsHistoryRepository;

import org.springframework.stereotype.Service;

/**
 * Fills the stored calendar from the provider.
 *
 * <p>One request per followed symbol, covering the whole span — the endpoint takes a real range,
 * so a ninety-day horizon costs exactly what one day costs. That is the property everything else
 * here rests on: nothing waits on this, because the tool and the digest read the store instead.
 *
 * <p>A symbol that has reported since its quarters were last asked for costs one request more.
 *
 * <p>Two entry points, doing different jobs at different rates:
 *
 * <ul>
 * <li>{@link #sweep()} — every followed symbol, whole horizon. Discovers new dates, propagates
 * reschedules, and stamps the freshness marker. Daily is enough; dates move over weeks.
 * <li>{@link #refreshNear()} — only symbols already dated inside the settle-back window, which is
 * two or three names rather than ninety. It exists because an actual EPS is published after the
 * reporting date, so without it a company reporting at midday would still card as pending at
 * night. It does <b>not</b> stamp the marker.
 * </ul>
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class EarningsCalendarSweepService {

	/**
	 * What a run did, for the log and for a caller that wants to report it.
	 *
	 * @param newlyFailed symbols refused this time that were not refused before — the only part
	 *     worth telling anyone about, since the standing refusals are a known plan limitation and
	 *     repeating them daily would train the reader to ignore the message
	 * @param unreachable symbols the provider never answered for — a timeout, not a refusal, so
	 *     never in {@code failedSymbols} or {@code newlyFailed}
	 */
	public record Swept(int symbols, int entries, List<String> failedSymbols,
			List<String> newlyFailed, List<String> neverReport, String reason,
			LocalDate coveredTo, List<String> unreachable) {
	}

	private final FinanceClient finance;

	private final FollowedSymbolsService followed;

	private final EarningsCalendarRepository calendar;

	/** The quarters a reported actual is checked against, asked for once per report. */
	private final EarningsHistoryRepository history;

	/** Read at each use, so a changed setting applies without a restart. */
	private final Supplier<EarningsProperties> earnings;

	/** For the never-reports flag, which the near refresh must honour as the full sweep does. */
	private final InstrumentSettings instruments;

	private final Clock clock;

	/**
	 * The full pass: every followed symbol, from the settle-back edge to the horizon.
	 *
	 * <p>The marker is written last, so a marker always implies the rows it describes are already
	 * stored — a run that dies midway leaves a stale marker rather than a lying fresh one.
	 */
	public Swept sweep() {
		if (!this.finance.isAvailable()) {
			// A state, not a failure. Everything else about the agent keeps working without a key.
			return new Swept(0, 0, List.of(), List.of(), List.of(),
					"no market-data API key is configured", null, List.of());
		}
		// Read before the new marker replaces it: a symbol is "newly" refused only relative to
		// what the last sweep already knew.
		Optional<EarningsCalendarRepository.Refresh> before = this.calendar.readRefresh();
		List<String> refusedBefore = before
				.map(EarningsCalendarRepository.Refresh::failedSymbols)
				.orElseGet(List::of);

		LocalDate today = LocalDate.now(this.clock);
		EarningsProperties.CalendarProperties settings = this.earnings.get().calendar();
		LocalDate from = today.minusDays(settings.settleBackDays());
		LocalDate to = today.plusDays(settings.horizonDays());

		FollowedSymbolsService.Resolution resolution = this.followed.resolve();
		List<FollowedSymbolsService.Followed> followed = resolution.followed();
		if (followed.isEmpty() && resolution.neverReport().isEmpty()) {
			// No snapshot is stored yet; a marker now would call an empty calendar fresh for a day.
			return new Swept(0, 0, List.of(), List.of(), List.of(), "no followed name is stored yet", null,
					List.of());
		}
		Swept fetched = fetchInto(followed, from, to, today, true);

		List<String> newlyFailed = fetched.failedSymbols().stream()
				.filter(symbol -> !refusedBefore.contains(symbol))
				.toList();
		Swept swept = new Swept(fetched.symbols(), fetched.entries(), fetched.failedSymbols(),
				newlyFailed, resolution.neverReport(), fetched.reason(), fetched.coveredTo(),
				fetched.unreachable());

		// An instrument that left the followed set is never fetched again, so nothing else would
		// ever retire its forward dates and they would be answered for as long as retention runs.
		// Its past is left alone: that is history, true whether or not the name is still held.
		//
		// Holdings that all vanished at once may be a faulty read, so they are given one more sweep.
		boolean lostEveryHolding = followed.stream().noneMatch(FollowedSymbolsService.Followed::held)
				&& before.map(EarningsCalendarRepository.Refresh::heldSymbols).filter(held -> !held.isEmpty())
						.isPresent();
		if (!lostEveryHolding) {
			this.calendar.removeUnfollowedFutures(today,
					followed.stream().map(FollowedSymbolsService.Followed::symbol).toList(), resolution.unpriced());
		}

		// Nothing answered and something timed out: an outage, not a sweep. Writing the marker
		// would call the calendar fresh for a day; leaving it lets the next tick try again.
		if (swept.symbols() == 0 && !swept.unreachable().isEmpty()) {
			log.warn("Earnings calendar sweep reached no symbol ({} unreachable); the marker is "
					+ "left as it was, so the next tick retries.", swept.unreachable().size());
			return swept;
		}

		this.calendar.writeRefresh(new EarningsCalendarRepository.Refresh(Instant.now(this.clock),
				followed.size(), swept.failedSymbols().size(), swept.failedSymbols(),
				followed.stream().map(FollowedSymbolsService.Followed::symbol).toList(),
				// Stored rather than swept: a name that did not answer keeps its rows.
				this.calendar.latestDateHeld().orElse(null), resolution.neverReport(),
				followed.stream().filter(FollowedSymbolsService.Followed::held)
						.map(FollowedSymbolsService.Followed::symbol).toList(),
				swept.unreachable()));

		log.info("Earnings calendar swept: {} symbol(s), {} entr(y/ies), {} failed{}{}{}.",
				followed.size(), swept.entries(), swept.failedSymbols().size(),
				swept.failedSymbols().isEmpty() ? "" : " " + swept.failedSymbols(),
				swept.unreachable().isEmpty() ? ""
						: ", " + swept.unreachable().size() + " unreachable " + swept.unreachable(),
				resolution.neverReport().isEmpty() ? ""
						: ", " + resolution.neverReport().size() + " never report "
								+ resolution.neverReport());
		if (!newlyFailed.isEmpty()) {
			// Louder than the line above, because a name that was covered yesterday and is not
			// today is the case nobody would otherwise notice until an earnings date passed in
			// silence.
			log.warn("Earnings coverage lost for {} — no earnings data will be held for these "
					+ "until a symbol the provider serves is set.", newlyFailed);
		}
		return swept;
	}

	/**
	 * The cheap pass: re-ask only about symbols already dated inside the settle-back window.
	 *
	 * <p>Deliberately does not touch the marker. It verifies a handful of symbols, and letting it
	 * mark the whole calendar fresh would let a full sweep that had been failing for days hide
	 * behind it — the calendar would report a confidence it had not earned.
	 */
	public Swept refreshNear() {
		if (!this.finance.isAvailable()) {
			return new Swept(0, 0, List.of(), List.of(), List.of(),
					"no market-data API key is configured", null, List.of());
		}
		LocalDate today = LocalDate.now(this.clock);
		LocalDate from = today.minusDays(this.earnings.get().calendar().settleBackDays());

		// Identity comes from the rows themselves, so this needs no broker snapshot at all.
		//
		// Filtered by the same flag the full sweep uses: an instrument flagged after its rows were
		// already stored would otherwise keep being fetched here for ever, since the full sweep
		// only retires its FUTURE rows and deliberately keeps the past.
		List<EarningsCalendarRepository.Entry> dated = this.calendar.inRange(from, today);
		List<String> excluded = dated.stream()
				.filter(entry -> !this.instruments.forIsin(entry.isin()).isReportingEarnings())
				.map(EarningsCalendarRepository.Entry::symbol)
				.distinct()
				.toList();
		List<FollowedSymbolsService.Followed> due = dated.stream()
				.filter(entry -> this.instruments.forIsin(entry.isin()).isReportingEarnings())
				.map(entry -> new FollowedSymbolsService.Followed(entry.isin(), entry.name(),
						entry.symbol()))
				.distinct()
				.toList();
		if (due.isEmpty()) {
			return new Swept(0, 0, List.of(), List.of(), excluded,
					"no followed name is dated in the settle-back window", null, List.of());
		}
		// Bounded to the window itself: the point is to pick up actuals, and re-fetching the whole
		// horizon here would make the cheap pass as expensive as the full one.
		Swept fetched = fetchInto(due, from, today, today, false);
		log.debug("Earnings near refresh: {} symbol(s), {} entr(y/ies), {} failed.",
				due.size(), fetched.entries(), fetched.failedSymbols().size());
		// Carries what it skipped, so the record means the same thing whichever pass produced it.
		Swept swept = new Swept(fetched.symbols(), fetched.entries(), fetched.failedSymbols(),
				fetched.newlyFailed(), excluded, fetched.reason(), fetched.coveredTo(),
				fetched.unreachable());
		return swept;
	}

	/**
	 * Withdraws a passed, unconfirmed date the provider has replaced with a later one.
	 *
	 * <p>A date from today on within {@code moved-within} is the same report moved: two reports
	 * cannot fall that close. No estimate is compared, since a revision would defeat it.
	 *
	 * <p>Left in place it answers "last reported" for a day on which nothing happened.
	 */
	private void retireMoved(String symbol, List<EarningsCalendarRepository.Entry> passed,
			List<FinanceClient.Earnings> found, LocalDate today) {
		long span = this.earnings.get().calendar().movedWithinDays();
		// Only dates inside settle-back were asked about; one still returned there is not moved.
		Set<LocalDate> returned = new HashSet<>();
		found.forEach(earnings -> returned.add(earnings.date()));
		List<LocalDate> moved = passed.stream()
				.filter(entry -> symbol.equals(entry.symbol()) && !entry.reported())
				.filter(entry -> !returned.contains(entry.date()))
				.filter(entry -> found.stream().anyMatch(later -> !later.date().isBefore(today)
						&& !later.date().isAfter(entry.date().plusDays(span))))
				.map(EarningsCalendarRepository.Entry::date)
				.toList();
		if (!moved.isEmpty()) {
			this.calendar.removeUnconfirmedOn(symbol, moved);
			log.info("Earnings date(s) {} for {} withdrawn: moved to a later date.", moved, symbol);
		}
	}

	/**
	 * Fills a passed entry's missing actual from the quarter it covers.
	 *
	 * <p>The calendar often never carries the actual for an ADR or a foreign listing while the
	 * quarters endpoint does. The covered quarter ended within {@code report-lag} before the date,
	 * and no other reported date of the instrument already claims it.
	 */
	private void fillActuals(FollowedSymbolsService.Followed instrument, LocalDate today) {
		long lag = this.earnings.get().calendar().reportLagDays();
		LocalDate from = today.minusDays(this.earnings.get().calendar().backfillWithinDays());
		// Read after this symbol's writes, and wider by the lag, so a date claiming a quarter is
		// seen beside the one it blocks.
		List<EarningsCalendarRepository.Entry> mine = this.calendar
				.inRange(from.minusDays(lag), today).stream()
				.filter(entry -> Objects.equals(instrument.isin(), entry.isin()))
				.toList();
		List<EarningsCalendarRepository.Entry> open = mine.stream()
				.filter(entry -> !entry.reported() && entry.date().isBefore(today)
						&& !entry.date().isBefore(from))
				.toList();
		if (open.isEmpty()) {
			return;
		}
		boolean due = this.history.read(instrument.symbol())
				.map(stored -> LocalDate.ofInstant(stored.fetchedAt(), this.clock.getZone())
						.isBefore(today))
				.orElse(true);
		if (due) {
			fetchQuarters(instrument);
		}
		List<EarningsHistoryRepository.Quarter> quarters = this.history.read(instrument.symbol())
				.map(EarningsHistoryRepository.History::quarters).orElse(List.of());
		List<EarningsCalendarRepository.Entry> filled = new ArrayList<>();
		for (EarningsCalendarRepository.Entry entry : open) {
			Optional<EarningsHistoryRepository.Quarter> covered = quarters.stream()
					.filter(quarter -> quarter.period().isBefore(entry.date()))
					.max(Comparator.comparing(EarningsHistoryRepository.Quarter::period))
					.filter(quarter -> !quarter.period().plusDays(lag).isBefore(entry.date()))
					.filter(quarter -> Objects.nonNull(quarter.actual()));
			if (covered.isEmpty()) {
				continue;
			}
			LocalDate period = covered.get().period();
			boolean claimed = mine.stream().anyMatch(other -> other != entry && other.reported()
					&& other.date().isAfter(period) && !other.date().isAfter(period.plusDays(lag)));
			if (claimed) {
				continue;
			}
			filled.add(new EarningsCalendarRepository.Entry(entry.symbol(), entry.isin(),
					entry.name(), entry.date(), entry.epsEstimate(), covered.get().actual(),
					entry.time(), entry.epsCurrency(), entry.fetchedAt()));
		}
		if (!filled.isEmpty()) {
			this.calendar.upsert(filled);
			log.info("Earnings actual(s) for {} filled from its quarters: {}.", instrument.symbol(),
					filled.stream().map(EarningsCalendarRepository.Entry::date).toList());
		}
	}

	/**
	 * Fetches each symbol once and applies the result.
	 *
	 * <p>{@code replaceFuture} separates the two passes. A full sweep asked about the whole horizon,
	 * so a future date the provider did not return is one it no longer carries, and the stored row
	 * must go or it becomes a date on which nothing happened.
	 *
	 * <p>The near pass asked only about the window behind today, so it knows nothing about the
	 * future and must not act as though it did.
	 */
	private Swept fetchInto(List<FollowedSymbolsService.Followed> followed, LocalDate from,
			LocalDate to, LocalDate today, boolean replaceFuture) {
		List<String> failed = new ArrayList<>();
		List<String> unreachable = new ArrayList<>();
		List<EarningsCalendarRepository.Entry> entries = new ArrayList<>();
		Instant fetchedAt = Instant.now(this.clock);
		// Read once, before any write: the passed dates a returned one may turn out to replace.
		List<EarningsCalendarRepository.Entry> recentlyPassed = !replaceFuture ? List.of()
				: this.calendar.inRange(
						today.minusDays(this.earnings.get().calendar().movedWithinDays()),
						today.minusDays(1));

		// An actual filled from the past quarters stays when the calendar itself still states none.
		Map<String, BigDecimal> actuals = new HashMap<>();
		this.calendar.inRange(from, today).stream().filter(EarningsCalendarRepository.Entry::reported)
				.forEach(entry -> actuals.put(entry.symbol() + entry.date(), entry.epsActual()));

		for (FollowedSymbolsService.Followed instrument : followed) {
			String symbol = instrument.symbol();
			List<FinanceClient.Earnings> found;
			try {
				found = this.finance.earnings(symbol, from, to);
			}
			catch (MarketDataException.RejectedKey ex) {
				throw ex;   // the same for every symbol: end the pass, and the Jobs page shows why
			}
			catch (MarketDataException.Unreachable ex) {
				// Not a refusal: the symbol is fine and the next sweep asks again.
				log.warn("Earnings calendar lookup for {} failed: {}", symbol, ex.getMessage());
				unreachable.add(symbol);
				continue;
			}
			catch (MarketDataException ex) {
				// One refusal must not lose the pass. Six symbols answer 403 permanently on the
				// free tier, so this is the steady state rather than an outage.
				log.warn("Earnings calendar lookup for {} failed: {}", symbol, ex.getMessage());
				failed.add(symbol);
				continue;
			}

			String currency = found.isEmpty() ? null : epsCurrency(instrument, to);
			List<EarningsCalendarRepository.Entry> stored = new ArrayList<>();
			for (FinanceClient.Earnings entry : found) {
				// The instrument's identity is stored beside the entry, so answering later needs
				// no broker snapshot to say which holding a symbol belongs to.
				stored.add(new EarningsCalendarRepository.Entry(symbol, instrument.isin(),
						instrument.name(), entry.date(), entry.epsEstimate(),
						Objects.isNull(entry.epsActual()) ? actuals.get(symbol + entry.date())
								: entry.epsActual(),
						entry.time(), currency, fetchedAt));
			}
			// Written before anything is removed, and per symbol rather than once at the end. The
			// other order deletes every symbol's forward dates and then loses them all if the one
			// bulk write fails; this way a failure costs the symbol it happened on.
			this.calendar.upsert(stored);
			entries.addAll(stored);
			askHistoryIfDue(instrument, stored, today);

			if (replaceFuture) {
				// From today INCLUSIVE. A date the provider has moved away from must be withdrawn
				// even once it has arrived, or it stays in the record as a day the name reported
				// on when nothing happened — which is what "last reported" would then answer.
				//
				// Behind today the provider is not authoritative: it drops past entries within
				// weeks, and the record is built precisely from what it drops. An entry carrying
				// an actual is never removed at all, whatever its date.
				Set<LocalDate> keep = new HashSet<>();
				found.stream().map(FinanceClient.Earnings::date)
						.filter(date -> !date.isBefore(today))
						.forEach(keep::add);
				this.calendar.removeUnconfirmedFrom(symbol, today, keep);
				retireMoved(symbol, recentlyPassed, found, today);
				// After the withdrawal, so a moved date is never filled with an older quarter.
				fillActuals(instrument, today);
			}
		}

		// The forward edge is what came back, not what was asked for. Asking 300 days out when the
		// provider publishes 270 would otherwise let the last 30 read as "nothing scheduled".
		LocalDate coveredTo = entries.stream()
				.map(EarningsCalendarRepository.Entry::date)
				.max(LocalDate::compareTo)
				.orElse(null);
		// newlyFailed is decided by the caller that knows the previous marker, not here.
		return new Swept(followed.size() - failed.size() - unreachable.size(), entries.size(),
				List.copyOf(failed), List.of(), List.of(), "ok", coveredTo, List.copyOf(unreachable));
	}

	/**
	 * The currency the symbol's EPS figures are stated in — the one already stored for it when
	 * there is one, so the provider is asked once per symbol rather than once per sweep.
	 *
	 * <p>Null when unknown. A failed lookup only leaves a figure unlabelled, so it never costs the
	 * symbol its dates.
	 */
	private String epsCurrency(FollowedSymbolsService.Followed instrument, LocalDate to) {
		Optional<String> stored = this.calendar.latestOnOrBefore(instrument.isin(), to)
				.filter(entry -> instrument.symbol().equals(entry.symbol()))
				.map(EarningsCalendarRepository.Entry::epsCurrency);
		if (stored.isPresent()) {
			return stored.get();
		}
		try {
			return this.finance.estimateCurrency(instrument.symbol()).orElse(null);
		}
		catch (RuntimeException ex) {
			log.warn("EPS currency lookup for {} failed: {}", instrument.symbol(), ex.getMessage());
			return null;
		}
	}

	/**
	 * Asks for the symbol's past quarters when it has reported since they were last asked for.
	 *
	 * <p>Once per report: the fetch time then falls after the reporting date. A symbol never asked
	 * about is due as soon as the calendar holds a reported entry for it, which is the backfill.
	 * A refusal is logged and retried on the next pass, since the symbol stays due.
	 */
	private void askHistoryIfDue(FollowedSymbolsService.Followed instrument,
			List<EarningsCalendarRepository.Entry> stored, LocalDate today) {
		Optional<LocalDate> reportedOn = stored.stream()
				.filter(EarningsCalendarRepository.Entry::reported)
				.map(EarningsCalendarRepository.Entry::date)
				.filter(date -> !date.isAfter(today))
				.max(LocalDate::compareTo)
				.or(() -> this.calendar.latestOnOrBefore(instrument.isin(), today)
						.filter(EarningsCalendarRepository.Entry::reported)
						.map(EarningsCalendarRepository.Entry::date));
		if (reportedOn.isEmpty()) {
			return;
		}
		boolean due = this.history.read(instrument.symbol())
				.map(held -> LocalDate.ofInstant(held.fetchedAt(), this.clock.getZone())
						.isBefore(reportedOn.get()))
				.orElse(true);
		if (due) {
			fetchQuarters(instrument);
		}
	}

	private void fetchQuarters(FollowedSymbolsService.Followed instrument) {
		try {
			List<EarningsHistoryRepository.Quarter> quarters =
					this.finance.quarters(instrument.symbol()).stream()
							.map(quarter -> new EarningsHistoryRepository.Quarter(quarter.period(),
									quarter.estimate(), quarter.actual()))
							.toList();
			this.history.merge(instrument.symbol(), instrument.isin(), quarters,
					Instant.now(this.clock));
		}
		catch (RuntimeException ex) {
			// Broader than the calendar's catch: an unreadable body here must not cost the sweep
			// the symbols after it, and the quarters only label or fill a figure.
			log.warn("Earnings history lookup for {} failed: {}", instrument.symbol(),
					ex.getMessage());
		}
	}
}
