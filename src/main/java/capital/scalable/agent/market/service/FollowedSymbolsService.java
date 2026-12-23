package capital.scalable.agent.market.service;

import capital.scalable.agent.portfolio.model.UnpricedHolding;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.portfolio.service.PortfolioService;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Which market-data symbols the agent follows: the held instruments, and the watched ones when
 * watchlist coverage is on.
 *
 * <p>Extracted so the sweep and the digest cannot disagree about what is followed. One list could
 * not disagree with itself while the digest fetched for itself.
 *
 * <p>Now that a sweep fills a store the digest reads, two lists would mean a name the digest looks
 * for and the sweep never fetched — which reads downstream as "not reporting" rather than as a gap.
 *
 * <p>The watchlist gate is an earnings setting rather than a market one because it is the earnings
 * cost it governs: including watched names is most of the symbol count, and therefore most of a
 * sweep.
 *
 * <p>An instrument with no market-data symbol is skipped, never guessed at from its name. The
 * broker supplies no ticker for most holdings, so the instrument table is what makes this list
 * non-empty at all.
 */
@RequiredArgsConstructor
@Service
public class FollowedSymbolsService {

	private final PortfolioService portfolio;

	private final InstrumentSettings instruments;

	/** Read at each use, so a changed setting applies without a restart. */
	private final Supplier<EarningsProperties> earnings;

	/**
	 * One followed instrument, as everything downstream needs to name it.
	 *
	 * @param held true for a holding, false for a name only watched; held wins when both
	 */
	public record Followed(String isin, String name, String symbol, boolean held) {

		/** A watched name, or one whose holding status the caller does not need. */
		public Followed(String isin, String name, String symbol) {
			this(isin, name, symbol, false);
		}
	}

	/**
	 * What the followed set resolves to, including what was deliberately left out.
	 *
	 * <p>An excluded instrument is carried rather than dropped: one that silently vanishes from
	 * the sweep looks exactly like one covered and simply not reporting, which is the confusion
	 * this whole store exists to prevent.
	 *
	 * @param neverReport instruments excluded because they do not report at all — funds
	 * @param unpriced ISINs the broker named without a price: not swept, but not left either
	 */
	public record Resolution(List<Followed> followed, List<String> neverReport, List<String> unpriced) {

		public Resolution(List<Followed> followed, List<String> neverReport) {
			this(followed, neverReport, List.of());
		}
	}

	/**
	 * The same set carrying each symbol's ISIN and name.
	 *
	 * <p>The sweep stores these beside every entry so a reader never has to resolve them again.
	 * Resolving at read time meant a broker snapshot per answer — the tool was store-backed and
	 * still took thirteen seconds, because the slow call had simply moved.
	 *
	 * <p>One entry point on purpose: a second accessor returning half of this invites a caller to
	 * take a broker snapshot the sweep has already paid for.
	 */
	public Resolution resolve() {
		return resolveIn(this.portfolio.snapshot());
	}

	/** The same resolution against a snapshot already in hand, so a caller reads the broker once. */
	public Resolution resolveIn(PortfolioService.Snapshot snapshot) {
		// A set keyed on encounter order: one symbol may be both held and watched, and fetching it
		// twice would pay the pacer twice for the same answer.
		LinkedHashSet<String> seen = new LinkedHashSet<>();
		List<Followed> resolved = new ArrayList<>();
		LinkedHashSet<String> neverReport = new LinkedHashSet<>();
		for (Holding holding : snapshot.holdings()) {
			add(resolved, seen, neverReport, holding.isin(), holding.name(), holding.ticker(), true);
		}
		// A name without a price today still reports, where the instrument table knows its symbol.
		for (UnpricedHolding unpriced : UnpricedHolding.in(snapshot.issues())) {
			add(resolved, seen, neverReport, unpriced.isin(), unpriced.name(), null, true);
		}
		if (this.earnings.get().includesWatchlist()) {
			for (WatchItem item : snapshot.watchlist()) {
				add(resolved, seen, neverReport, item.isin(), item.name(), item.ticker(), false);
			}
			for (String isin : snapshot.unpricedIsins()) {
				add(resolved, seen, neverReport, isin,
						Objects.toString(this.instruments.forIsin(isin).name(), symbolFor(isin, null)), null, false);
			}
		}
		return new Resolution(List.copyOf(resolved), List.copyOf(neverReport), snapshot.unpricedIsins());
	}

	private void add(List<Followed> resolved, LinkedHashSet<String> seen,
			LinkedHashSet<String> neverReport, String isin, String name, String ticker,
			boolean held) {
		// An instrument that never reports is not a coverage gap and no symbol would fix it.
		// Recorded rather than merely skipped: excluded-by-design and covered-but-quiet are
		// different answers, and only one of them is worth anyone's attention.
		if (!this.instruments.forIsin(isin).isReportingEarnings()) {
			String label = symbolFor(isin, ticker);
			neverReport.add(Objects.isNull(label) ? isin : label);
			return;
		}
		String symbol = symbolFor(isin, ticker);
		// One symbol may be both held and watched, and fetching it twice would pay the pacer twice
		// for the same answer.
		if (Objects.nonNull(symbol) && seen.add(symbol)) {
			resolved.add(new Followed(isin, name, symbol, held));
		}
	}

	private String symbolFor(String isin, String ticker) {
		String symbol = this.instruments.forIsin(isin).symbolOr(ticker);
		return !StringUtils.hasText(symbol) ? null : symbol;
	}
}
