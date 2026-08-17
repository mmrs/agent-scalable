package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.market.client.FinanceClient;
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
	 * <p>The retired system had a {@code price_lookback_days} setting whose only tested value was
	 * this one. Carrying the key without the multi-day candle lookup behind it would have made a
	 * dead setting look live, which is the worse of the two omissions.
	 */
	private static final int LOOKBACK_DAYS = 1;

	/** What one pass found, and what it looked at to find it. */
	public record Pass(List<EarningsHit> hits, int candidates, String horizon, String reason) {
	}

	private final PortfolioService portfolio;

	private final FinanceClient finance;

	private final InstrumentSettings instruments;

	private final EarningsProperties earnings;

	/**
	 * Which day this pass evaluates, and its label.
	 *
	 * <p>Decided purely by the wall clock against the configured boundary, never by which slot
	 * fired the run — so the answer stays correct when the times are edited later, which is exactly
	 * the sort of change nobody re-checks this against.
	 */
	String horizonAt(LocalTime now) {
		return now.isBefore(this.earnings.tomorrowFrom()) ? "today" : "tomorrow";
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
		if (!this.finance.isAvailable()) {
			// A state, not a failure: everything else about the agent keeps working.
			return new Pass(List.of(), 0, horizon, "no market-data API key is configured");
		}

		LocalDate target = "tomorrow".equals(horizon) ? today.plusDays(1) : today;
		List<Candidate> candidates = candidates(this.portfolio.snapshot());
		if (candidates.isEmpty()) {
			return new Pass(List.of(), 0, horizon,
					"no holding or watchlist name maps to a finance symbol");
		}

		BigDecimal threshold = this.earnings.moveAlertPct();
		List<EarningsHit> hits = new ArrayList<>();
		for (Candidate candidate : candidates) {
			FinanceClient.Earnings entry;
			try {
				entry = this.finance.earnings(candidate.symbol(), target).orElse(null);
			}
			catch (MarketDataException ex) {
				// One bad lookup must not lose the rest of the pass.
				log.warn("Earnings lookup for {} failed: {}", candidate.symbol(), ex.getMessage());
				continue;
			}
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
					horizon, entry.reported(), false, change, candidate.price(),
					candidate.previousClose(), LOOKBACK_DAYS, candidate.currency(),
					entry.epsEstimate(), entry.epsActual(),
					candidate.held() && this.earnings.includesPortfolioPnl()
							? candidate.unrealizedPercent() : null,
					candidate.held()));
		}
		return new Pass(List.copyOf(hits), candidates.size(), horizon, "ok");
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
	private List<Candidate> candidates(PortfolioService.Snapshot snapshot) {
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
		if (this.earnings.includesWatchlist()) {
			for (WatchItem item : snapshot.watchlist()) {
				String symbol = symbolFor(item.isin(), item.ticker());
				if (Objects.isNull(symbol)) {
					continue;
				}
				rows.add(new Candidate(item.isin(), item.name(), item.ticker(), symbol,
						item.dayChangePercent(), false, item.price(), item.previousClose(),
						item.currency(), null));
			}
		}
		return rows;
	}

	private String symbolFor(String isin, String ticker) {
		String symbol = this.instruments.forIsin(isin).symbolOr(ticker);
		return !StringUtils.hasText(symbol) ? null : symbol;
	}
}
