package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.exception.MarketDataException;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.schedule.model.EarningsHit;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * One earnings-digest pass: which held and watched instruments report on the day being checked,
 * and how each moved on the last trading day.
 *
 * <p>The move is read from the same broker snapshot the monitor uses — free, and more trustworthy
 * than a public quote. Only the calendar comes from the market-data API, which the broker does not
 * carry. A snapshot entry with no previous close falls back to one quote lookup.
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class EarningsDigestService {

	/**
	 * The previous price is yesterday's close and nothing else.
	 *
	 * <p>A constant rather than a setting: without the multi-day candle lookup behind it, a
	 * {@code price-lookback-days} key would be a dead setting that looks live, which is the worse
	 * of the two omissions.
	 */
	private static final int LOOKBACK_DAYS = 1;

	/**
	 * What one pass found, and what it looked at to find it.
	 *
	 * @param small how many report but moved too little to card, so an empty pass is not an empty day
	 */
	public record Pass(List<EarningsHit> hits, int candidates, String horizon, String reason,
			boolean evaluated, int small) {

		public Pass(List<EarningsHit> hits, int candidates, String horizon, String reason, boolean evaluated) {
			this(hits, candidates, horizon, reason, evaluated, 0);
		}

		/** The ordinary case: the pass ran and its emptiness, if any, is an answer. */
		public Pass(List<EarningsHit> hits, int candidates, String horizon, String reason) {
			this(hits, candidates, horizon, reason, true);
		}

		/**
		 * A pass that could not look, so its emptiness says nothing about the day.
		 *
		 * <p>Delivering this as "no earnings" would be a false negative on the one channel the
		 * user actually reads.
		 */
		static Pass unevaluated(String horizon, String reason) {
			return new Pass(List.of(), 0, horizon, reason, false);
		}
	}

	private final PortfolioService portfolio;

	private final FinanceClient finance;

	private final InstrumentSettings instruments;

	/** Read at each use, so a changed setting applies without a restart. */
	private final Supplier<EarningsProperties> earnings;

	/**
	 * The stored calendar this pass reads instead of asking the provider.
	 *
	 * <p>The quote fallback in {@link #changeFor} still calls out, because that is a price and not
	 * a calendar entry — the broker snapshot simply does not carry a previous close for most of
	 * this account.
	 */
	private final EarningsCalendarRepository calendar;

	/**
	 * Which day this pass evaluates, and its label.
	 *
	 * <p>Decided purely by the wall clock against the configured boundary, never by which slot
	 * fired the run — so the answer stays correct when the times are edited later, which is exactly
	 * the sort of change nobody re-checks this against.
	 */
	String horizonAt(LocalTime now) {
		return now.isBefore(this.earnings.get().tomorrowFrom()) ? "today" : "tomorrow";
	}

	public Pass run(LocalDate today, LocalTime now) {
		return runOn(today, horizonAt(now));
	}

	/**
	 * The same pass for a named horizon, for a run asked for rather than scheduled.
	 *
	 * <p>The scheduled path routes through here too, so a manual run and a slot cannot disagree
	 * about what "tomorrow" means — the only difference between them is who decided the horizon.
	 */
	public Pass runOn(LocalDate today, String horizon) {
		if (this.calendar.readRefresh().isEmpty()) {
			// Cold, not empty. Saying "nothing reports today" from a calendar that has never been
			// swept would be a confident claim built from no data — the sweep fills it, and until
			// it has, this pass has nothing to report rather than nothing to say.
			return Pass.unevaluated(horizon,
					"the stored earnings calendar has not been swept yet");
		}

		LocalDate target = "tomorrow".equals(horizon) ? today.plusDays(1) : today;
		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();
		if (snapshot.issues().contains(PortfolioService.NOTHING_STORED)) {
			return Pass.unevaluated(horizon, "no portfolio read has been stored yet");
		}
		// One database read for the whole day rather than a provider request per candidate —
		// ninety of them behind a 1100ms pacer on every scheduled pass. The sweep pays that cost
		// once, off the critical path; a pass reads what it left.
		List<EarningsCalendarRepository.Entry> stored = this.calendar.inRange(target, target);
		List<Candidate> candidates = candidates(snapshot, stored);
		if (candidates.isEmpty()) {
			return new Pass(List.of(), 0, horizon,
					"no holding or watchlist name maps to a finance symbol");
		}

		List<EarningsHit> hits = hitsFor(candidates, stored, entry -> horizon);
		int small = (int) candidates.stream().filter(each -> stored.stream()
				.anyMatch(entry -> entry.symbol().equals(each.symbol()))).count() - hits.size();
		return new Pass(hits, candidates.size(), horizon, small == 0 ? "ok"
				: small + " more report but moved less than agent.earnings.move-alert-pct", true, small);
	}

	/**
	 * Names that reported on the last trading day and have results out, for the day's first slot.
	 *
	 * <p>A stored date can be a day late until the company has reported — Snowflake stood at the
	 * 3rd after reporting on the 2nd — so no pass carded it. Only an actual figure counts.
	 * A name the evening pass already carded is carded again; nothing records what was sent.
	 */
	public List<EarningsHit> reportedSince(LocalDate today) {
		if (this.calendar.readRefresh().isEmpty()) {
			return List.of();
		}
		LocalDate from = today.minusDays(DayOfWeek.MONDAY.equals(today.getDayOfWeek()) ? 3 : 1);
		List<EarningsCalendarRepository.Entry> out = this.calendar.inRange(from, today.minusDays(1))
				.stream().filter(EarningsCalendarRepository.Entry::reported).toList();
		return hitsFor(candidates(this.portfolio.snapshot(), out), out,
				entry -> entry.date().equals(today.minusDays(1)) ? "yesterday"
						: "on " + entry.date().getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH));
	}

	private List<EarningsHit> hitsFor(List<Candidate> candidates,
			List<EarningsCalendarRepository.Entry> stored,
			Function<EarningsCalendarRepository.Entry, String> horizon) {
		BigDecimal threshold = this.earnings.get().moveAlertPct();
		Map<String, EarningsCalendarRepository.Entry> reporting = new HashMap<>();
		for (EarningsCalendarRepository.Entry entry : stored) {
			reporting.put(entry.symbol(), entry);
		}
		List<EarningsHit> hits = new ArrayList<>();
		for (Candidate candidate : candidates) {
			EarningsCalendarRepository.Entry entry = reporting.get(candidate.symbol());
			if (Objects.isNull(entry)) {
				continue;
			}

			BigDecimal change = changeFor(candidate);
			// A move below the configured floor is not worth a card. Absent is not below it:
			// "we do not know how it moved" differs from "it barely moved", and only the second
			// is noise.
			if (Objects.nonNull(change) && change.abs().compareTo(threshold) < 0) {
				continue;
			}
			// No dedup across passes. Each one re-fires on whatever is true right now, which is
			// how the same company cards as ⏳ pending in the morning and ✅ reported at night.
			hits.add(new EarningsHit(candidate.isin(), candidate.name(),
					!StringUtils.hasText(candidate.ticker()) ? candidate.symbol()
							: candidate.ticker(),
					horizon.apply(entry), entry.reported(), false, change, candidate.price(),
					candidate.previousClose(), LOOKBACK_DAYS, candidate.currency(),
					entry.epsEstimate(), entry.epsActual(), entry.epsCurrency(),
					candidate.held() && this.earnings.get().includesPortfolioPnl()
							? candidate.unrealizedPercent() : null,
					candidate.held()));
		}
		return List.copyOf(hits);
	}

	/**
	 * The snapshot's own move, or one quote lookup when the broker supplied no previous close —
	 * which on this account is the usual case, so without the fallback nearly every card would read
	 * "last-close move unavailable".
	 */
	private BigDecimal changeFor(Candidate candidate) {
		if (Objects.nonNull(candidate.changePercent())) {
			return candidate.changePercent();
		}
		try {
			return this.finance.quote(candidate.symbol()).changePercent().orElse(null);
		}
		catch (MarketDataException ex) {
			log.warn("Quote lookup for {} failed: {}", candidate.symbol(), ex.getMessage());
			return null;
		}
	}

	private record Candidate(String isin, String name, String ticker, String symbol,
			BigDecimal changePercent, boolean held, BigDecimal price, BigDecimal previousClose,
			String currency, BigDecimal unrealizedPercent) {
	}

	/**
	 * Everything in scope: holdings always, watched names when configured.
	 *
	 * <p>An instrument with no finance symbol is skipped rather than guessed at from its name. The
	 * broker supplies no ticker for most holdings, so the configured symbol table is what makes
	 * this list non-empty at all.
	 */
	private List<Candidate> candidates(PortfolioService.Snapshot snapshot,
			List<EarningsCalendarRepository.Entry> stored) {
		List<Candidate> rows = new ArrayList<>();
		for (Holding holding : snapshot.holdings()) {
			String symbol = symbolFor(holding.isin(), holding.ticker());
			if (Objects.isNull(symbol)) {
				continue;
			}
			rows.add(new Candidate(holding.isin(), holding.name(), holding.ticker(), symbol,
					holding.dayChangePercent(), true, holding.price(), holding.previousClose(),
					holding.currency(), holding.unrealizedPercent()));
		}
		if (this.earnings.get().includesWatchlist()) {
			for (WatchItem item : snapshot.watchlist()) {
				String symbol = symbolFor(item.isin(), item.ticker());
				// A name that is held as well is already in, with its position's figures.
				if (Objects.isNull(symbol) || rows.stream().anyMatch(row -> row.symbol().equals(symbol)
						|| row.isin().equals(item.isin()))) {
					continue;
				}
				rows.add(new Candidate(item.isin(), item.name(), item.ticker(), symbol,
						item.dayChangePercent(), snapshot.holdsUnpriced(item.isin()), item.price(), item.previousClose(),
						item.currency(), null));
			}
		}
		// Named by the broker without a price: it reports all the same. Without a ticker either, so
		// a symbol the table lacks comes from the date stored while there was one.
		for (String isin : snapshot.unpricedIsins()) {
			String symbol = symbolFor(isin, stored.stream().filter(entry -> isin.equals(entry.isin()))
					.map(EarningsCalendarRepository.Entry::symbol).findFirst().orElse(null));
			boolean held = snapshot.holdsUnpriced(isin);
			if (Objects.isNull(symbol) || !(held || this.earnings.get().includesWatchlist())
					|| rows.stream().anyMatch(row -> row.symbol().equals(symbol) || row.isin().equals(isin))) {
				continue;
			}
			rows.add(new Candidate(isin, Objects.requireNonNullElse(this.instruments.forIsin(isin).name(), symbol), null,
					symbol, null, held, null, null, snapshot.currency(), null));
		}
		return rows;
	}

	/**
	 * The symbol to look this instrument up under, or null when it should not be looked up at all.
	 *
	 * <p>An instrument that never reports is excluded here as well as in the sweep. The two must
	 * agree on what is followed — a fund counted as a candidate here would be reported as
	 * "checked" when nothing ever checks it, and carded if a stale row survived.
	 */
	private String symbolFor(String isin, String ticker) {
		AgentProperties.InstrumentProperties settings = this.instruments.forIsin(isin);
		if (!settings.isReportingEarnings()) {
			return null;
		}
		String symbol = settings.symbolOr(ticker);
		return !StringUtils.hasText(symbol) ? null : symbol;
	}
}
