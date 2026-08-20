package capital.scalable.agent.market.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.market.exception.MarketDataException;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;

import org.springframework.stereotype.Service;

/**
 * Fills the stored calendar from the provider.
 *
 * <p>One request per followed symbol, covering the whole span — the endpoint takes a real range,
 * so a ninety-day horizon costs exactly what one day costs. That is the property everything else
 * here rests on: nothing waits on this, because the tool and the digest read the store instead.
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
	 */
	public record Swept(int symbols, int entries, List<String> failedSymbols,
			List<String> newlyFailed, List<String> neverReport, String reason,
			LocalDate coveredTo) {
	}

	private final FinanceClient finance;

	private final FollowedSymbolsService followed;

	private final EarningsCalendarRepository calendar;

	private final EarningsProperties earnings;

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
					"no market-data API key is configured", null);
		}
		// Read before the new marker replaces it: a symbol is "newly" refused only relative to
		// what the last sweep already knew.
		List<String> refusedBefore = this.calendar.readRefresh()
				.map(EarningsCalendarRepository.Refresh::failedSymbols)
				.orElseGet(List::of);

		LocalDate today = LocalDate.now(this.clock);
		EarningsProperties.CalendarProperties settings = this.earnings.calendar();
		LocalDate from = today.minusDays(settings.settleBackDays());
		LocalDate to = today.plusDays(settings.horizonDays());

		FollowedSymbolsService.Resolution resolution = this.followed.resolve();
		List<FollowedSymbolsService.Followed> followed = resolution.followed();
		Swept fetched = fetchInto(followed, from, to, today, true);

		List<String> newlyFailed = fetched.failedSymbols().stream()
				.filter(symbol -> !refusedBefore.contains(symbol))
				.toList();
		Swept swept = new Swept(fetched.symbols(), fetched.entries(), fetched.failedSymbols(),
				newlyFailed, resolution.neverReport(), fetched.reason(), fetched.coveredTo());

		// An instrument that left the followed set is never fetched again, so nothing else would
		// ever retire its forward dates and they would be answered for as long as retention runs.
		// Its past is left alone: that is history, true whether or not the name is still held.
		this.calendar.removeUnfollowedFutures(today,
				followed.stream().map(FollowedSymbolsService.Followed::symbol).toList());

		this.calendar.writeRefresh(new EarningsCalendarRepository.Refresh(Instant.now(this.clock),
				followed.size(), swept.failedSymbols().size(), swept.failedSymbols(),
				followed.stream().map(FollowedSymbolsService.Followed::symbol).toList(),
				swept.coveredTo(), resolution.neverReport()));

		log.info("Earnings calendar swept: {} symbol(s), {} entr(y/ies), {} failed{}{}.",
				followed.size(), swept.entries(), swept.failedSymbols().size(),
				swept.failedSymbols().isEmpty() ? "" : " " + swept.failedSymbols(),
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
					"no market-data API key is configured", null);
		}
		LocalDate today = LocalDate.now(this.clock);
		LocalDate from = today.minusDays(this.earnings.calendar().settleBackDays());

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
					"no followed name is dated in the settle-back window", null);
		}
		// Bounded to the window itself: the point is to pick up actuals, and re-fetching the whole
		// horizon here would make the cheap pass as expensive as the full one.
		Swept fetched = fetchInto(due, from, today, today, false);
		log.debug("Earnings near refresh: {} symbol(s), {} entr(y/ies), {} failed.",
				due.size(), fetched.entries(), fetched.failedSymbols().size());
		// Carries what it skipped, so the record means the same thing whichever pass produced it.
		Swept swept = new Swept(fetched.symbols(), fetched.entries(), fetched.failedSymbols(),
				fetched.newlyFailed(), excluded, fetched.reason(), fetched.coveredTo());
		return swept;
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
		List<EarningsCalendarRepository.Entry> entries = new ArrayList<>();
		Instant fetchedAt = Instant.now(this.clock);

		for (FollowedSymbolsService.Followed instrument : followed) {
			String symbol = instrument.symbol();
			List<FinanceClient.Earnings> found;
			try {
				found = this.finance.earnings(symbol, from, to);
			}
			catch (MarketDataException ex) {
				// One refusal must not lose the pass. Six symbols answer 403 permanently on the
				// free tier, so this is the steady state rather than an outage.
				log.warn("Earnings calendar lookup for {} failed: {}", symbol, ex.getMessage());
				failed.add(symbol);
				continue;
			}

			List<EarningsCalendarRepository.Entry> stored = new ArrayList<>();
			for (FinanceClient.Earnings entry : found) {
				// The instrument's identity is stored beside the entry, so answering later needs
				// no broker snapshot to say which holding a symbol belongs to.
				stored.add(new EarningsCalendarRepository.Entry(symbol, instrument.isin(),
						instrument.name(), entry.date(), entry.epsEstimate(), entry.epsActual(),
						fetchedAt));
			}
			// Written before anything is removed, and per symbol rather than once at the end. The
			// other order deletes every symbol's forward dates and then loses them all if the one
			// bulk write fails; this way a failure costs the symbol it happened on.
			this.calendar.upsert(stored);
			entries.addAll(stored);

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
			}
		}

		// The forward edge is what came back, not what was asked for. Asking 300 days out when the
		// provider publishes 270 would otherwise let the last 30 read as "nothing scheduled".
		LocalDate coveredTo = entries.stream()
				.map(EarningsCalendarRepository.Entry::date)
				.max(LocalDate::compareTo)
				.orElse(null);
		// newlyFailed is decided by the caller that knows the previous marker, not here.
		return new Swept(followed.size() - failed.size(), entries.size(), List.copyOf(failed),
				List.of(), List.of(), "ok", coveredTo);
	}
}
