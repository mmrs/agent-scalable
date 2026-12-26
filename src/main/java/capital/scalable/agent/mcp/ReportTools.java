package capital.scalable.agent.mcp;

import capital.scalable.agent.ingest.service.IngestStateService;
import capital.scalable.agent.ingest.model.IngestDataset;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.cash.service.ProjectionCalculatorService;
import capital.scalable.agent.cash.service.ProjectionService;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.market.client.LogoCache;
import capital.scalable.agent.research.entity.ResearchEntity;
import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.research.service.ResearchStoreService;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.portfolio.service.PriceWindowService;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.reports.model.VolumeReport;
import capital.scalable.agent.reports.model.MarketReport;
import capital.scalable.agent.reports.model.Granularity;
import capital.scalable.agent.reports.model.NewsSentiment;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.reports.model.InstrumentPrices;
import capital.scalable.agent.reports.model.PortfolioBrief;
import capital.scalable.agent.reports.model.PortfolioReport;
import capital.scalable.agent.reports.model.UpcomingEarnings;
import capital.scalable.agent.reports.service.BriefDocuments;
import capital.scalable.agent.reports.service.EarningsReactionReportService;
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * Building and finding reports.
 *
 * <p>The caller supplies research and nothing else. Every figure comes from the engine, and the
 * layout is neither supplied nor reachable — so a report cannot contain a number the caller
 * chose, and cannot be restyled into something that looks official but is not (design D9).
 *
 * <p>Hand-wired in {@code ScheduleConfiguration} rather than annotated (§7): the logo cache and
 * alert delivery are optional beans resolved through {@code ObjectProvider}, and the clock arrives
 * already zoned, since every use of it here stamps a civil date on a rendered report.
 */
public class ReportTools implements BriefDocuments {

	private final PortfolioService portfolio;

	private final ReportDocumentService documents;

	private final java.util.function.IntSupplier maxNews;

	private final Clock clock;

	/** Where model-backed runs are kept; null in a run that wires none. */
	private ResearchStoreService research;

	public void setResearch(ResearchStoreService research) {
		this.research = research;
	}

	private final TradeNormaliserService trades;

	private final IncomeHistoryRepository income;

	private final RealizedLedgerService ledger;

	private final LogoCache logos;

	/**
	 * The price store's view, or null in a run that has none.
	 *
	 * <p>Optional so a fixture render degrades to dashes instead of failing. Every change column
	 * then reads as unavailable, which is exactly what an empty store means.
	 */
	private PriceWindowService prices;

	public void setPrices(PriceWindowService prices) {
		this.prices = prices;
	}

	/** Every followed or once traded instrument's name by ISIN; a brief outlives the holding it is about. */
	private Supplier<Map<String, String>> names = Map::of;

	public void setNames(Supplier<Map<String, String>> names) {
		this.names = names;
	}

	private IngestStateService ingest;

	public void setIngest(IngestStateService ingest) {
		this.ingest = ingest;
	}

	/** The projection's inputs, or null in a run that wires none — the tool then says so. */
	private ProjectionService projection;

	public void setProjection(ProjectionService projection) {
		this.projection = projection;
	}

	/** The earnings reaction writer, or null in a run that wires none — the tool then says so. */
	private EarningsReactionReportService reactions;

	public void setReactions(EarningsReactionReportService reactions) {
		this.reactions = reactions;
	}

	/** The stored earnings calendar, or null in a run that wires none. */
	private EarningsCalendarRepository calendar;

	private int calendarDays;

	/** @param within how far ahead both briefs list reporting dates, in whole days */
	public void setCalendar(EarningsCalendarRepository calendar, Duration within) {
		Objects.requireNonNull(calendar, "calendar");
		if (within.isNegative() || within.isZero() || !within.equals(Duration.ofDays(within.toDays()))) {
			throw new IllegalStateException(
					"agent.reports.upcoming-earnings-within must be whole days, at least one: " + within);
		}
		this.calendar = calendar;
		this.calendarDays = Math.toIntExact(within.toDays());
	}

	/** Without an income store — the shape a test that only exercises realized figures wants. */
	public ReportTools(PortfolioService portfolio, ReportDocumentService documents, java.util.function.IntSupplier maxNews,
			Clock clock, TradeNormaliserService trades, RealizedLedgerService ledger) {
		this(portfolio, documents, maxNews, clock, trades, ledger, null, null);
	}

	/**
	 * @param logos where per-holding logos are kept, or null to do without them —
	 *     which is also what a fixture run gets, since fetching a logo is a network call and
	 *     offline means none happen
	 */
	public ReportTools(PortfolioService portfolio, ReportDocumentService documents, java.util.function.IntSupplier maxNews,
			Clock clock, TradeNormaliserService trades, RealizedLedgerService ledger,
			IncomeHistoryRepository income, LogoCache logos) {
		this.portfolio = portfolio;
		this.documents = documents;
		this.maxNews = maxNews;
		this.clock = clock;
		this.trades = trades;
		this.ledger = ledger;
		this.income = income;
		this.logos = logos;
	}

	/**
	 * The income the store holds, or none where there is no store.
	 *
	 * <p>Optional the way the trade cache is: a report must still build without one, and an empty
	 * list renders as "no income records" rather than as zeroes that look measured.
	 */
	private List<IncomeHistoryRepository.StoredIncome> cachedIncome() {
		return Objects.isNull(this.income) ? List.of() : this.income.all();
	}

	/**
	 * Held positions with a previous close attached, so the brief's day change can be computed.
	 *
	 * <p>The aggregation itself is left to {@code Snapshot}, which already knows to report nothing
	 * rather than sum the priced rows and call the total today's move. This only supplies the
	 * field it was missing.
	 *
	 * <p>Taken from the price store, not from a quote. The broker's own close is kept where it
	 * supplied one — that is the exchange's print and better than an observation — and the store
	 * fills the rest, which on this account is nearly all of them.
	 */
	private List<Holding> withCloses(List<Holding> holdings, PriceWindowService.PriceView view) {
		List<Holding> out = new ArrayList<>();
		for (var held : holdings) {
			BigDecimal close = Objects.isNull(held.previousClose())
					? view.previousCloses().get(held.isin()) : held.previousClose();
			out.add(Objects.isNull(close) ? held : new Holding(
					held.isin(), held.name(), held.ticker(), held.quantity(), held.price(),
					held.averageCost(), held.currency(), close, held.reportedValue(),
					held.staleQuote()));
		}
		return List.copyOf(out);
	}

	/**
	 * Watchlist items with a previous close attached.
	 *
	 * <p>The expensive way is one {@code broker quote} per watched name, which on this account is
	 * most of a hundred calls per brief. The store answers the same question for nothing, so the
	 * column is always on rather than gated behind a setting.
	 */
	private List<WatchItem> withDayChange(List<WatchItem> watchlist,
			PriceWindowService.PriceView view) {
		List<WatchItem> out = new ArrayList<>();
		for (var item : watchlist) {
			BigDecimal close = view.previousCloses().get(item.isin());
			out.add(Objects.isNull(close) ? item : new WatchItem(
					item.isin(), item.name(), item.ticker(), item.price(), item.currency(),
					item.staleQuote(), close));
		}
		return List.copyOf(out);
	}

	/**
	 * The whole portfolio's prices, read once.
	 *
	 * <p>One query, not one per instrument per window. Asking separately cost over a thousand
	 * sequential round trips to a remote replica set for a single brief, which would have traded
	 * the broker's rate limit for the database's latency rather than removing the cost.
	 */
	private PriceWindowService.PriceView priceView(List<Holding> holdings,
			List<WatchItem> watchlist, LocalDate today) {
		if (Objects.isNull(this.prices)) {
			return PriceWindowService.PriceView.EMPTY;
		}
		Map<String, BigDecimal> current = new LinkedHashMap<>();
		holdings.forEach(held -> current.put(held.isin(), held.price()));
		watchlist.forEach(item -> current.put(item.isin(), item.price()));
		return this.prices.viewFor(current, today);
	}

	/** Every window, plus the day's bar and the trailing year, for each name the brief draws. */
	private static Map<String, InstrumentPrices> pricesFor(List<Holding> holdings,
			List<WatchItem> watchlist, PriceWindowService.PriceView view) {
		Map<String, InstrumentPrices> out = new LinkedHashMap<>();
		holdings.forEach(held -> out.put(held.isin(), new InstrumentPrices(
				view.changesFor(held.isin()), view.today().get(held.isin()),
				view.extremesFor(held.isin()))));
		watchlist.forEach(item -> out.put(item.isin(), new InstrumentPrices(
				view.changesFor(item.isin()), view.today().get(item.isin()),
				view.extremesFor(item.isin()))));
		return Map.copyOf(out);
	}

	/** Keeps a logo for each name the brief lists, held and watched, for the console to serve. */
	private void collectLogos(List<Verdict> holdings, List<WatchItem> watchlist) {
		if (Objects.nonNull(this.logos)) {
			this.logos.collect(Stream.concat(watchlist.stream().map(WatchItem::isin),
					holdings.stream().map(Verdict::isin)).toList());
		}
	}

	/**
	 * @param yearGrossGains this calendar year's winning sales summed alone, before any loss
	 *     offsets them — the figure a per-sale withholding display corresponds to, which the net
	 *     total hides and which cannot be recovered from day-level series
	 * @param yearGrossLosses the losing sales alone, negative
	 */
	public record BuiltPnl(int sales, int unmatched, String total,
			String yearGrossGains, String yearGrossLosses, String currency,

			/**
			 * The total before withholding (settled total plus stored tax), null until any
			 * sale is enriched. The headline total is settled cash, already net of tax.
			 */
			String grossBeforeWithholding, String knownTax, long enrichedSales,

			/**
			 * The report date's own day, week, month and year — the rows the rendered page shows
			 * as the newest of each grouping, null where nothing sold in that period.
			 *
			 * <p>Returned because chat reads this record and never the file: without them the only
			 * honest answer to "what did I make today" was that no tool computed one, while the
			 * page it had just written did.
			 */
			Period today, Period thisWeek, Period thisMonth, Period thisYear,

			/** When the trades were last read from the broker. */
			String dataAsOf) {
	}

	/**
	 * One period's realized figure, as chat quotes it.
	 *
	 * @param key the period as the report labels it — {@code 2026-09-22}, {@code 2026-W39},
	 *     {@code 2026-09}, {@code 2026}
	 * @param taxWithheld withholding stored against those sales, null when none of them carries a
	 *     figure — unknown, not nil
	 */
	public record Period(String key, String realized, int sales, String taxWithheld) {

		/** Null rather than a zero row, so a period nobody traded cannot read as a flat one. */
		static Period from(Optional<PnlReport.ByPeriod> period) {
			return period.map(row -> new Period(row.key(),
							row.gain().setScale(2, RoundingMode.HALF_UP).toPlainString(),
							row.sales(),
							row.taxKnown()
									? row.taxWithheld().setScale(2, RoundingMode.HALF_UP)
											.toPlainString()
									: null))
					.orElse(null);
		}
	}

	@McpTool(name = "report_pnl",
			description = "The realized profit-and-loss figures: every sale matched FIFO "
					+ "against the oldest open purchases. Amounts are settled cash — net of the "
					+ "tax the broker withheld at settlement; the stored per-sale tax makes the "
					+ "before-withholding gross derivable. Order fees are billed as separate cash "
					+ "transactions, never inside trade amounts. Sales with no matching purchase "
					+ "are reported separately and excluded from the total, never given an "
					+ "invented cost basis. The full report is the console's Realized P&L page.")
	public BuiltPnl buildPnlReport() {
		// Built entirely from the store: the trades are what the scheduled sync cached, the income
		// beside them, and the FIFO matching is pure.
		//
		// No position is read. This report shows none, and the snapshot that used to stand here
		// bought a configured currency and two badges for four broker reads. What remains is the
		// session check, which no artifact may skip.
		PortfolioService.Stamp stamp = this.portfolio.stamp();
		TradeNormaliserService.CachedLedger cached = this.trades.cachedForLedger();
		RealizedLedgerService.Report report = this.ledger.compute(
				cached.trades(), stamp.currency(), cached.taxes());

		LocalDate today = LocalDate.now(this.clock);
		PnlReport pnl = PnlReport.from(today, LocalTime.now(this.clock),
				stamp.sessionMode(), stamp.agentMode(), report, cachedIncome(), 0,
				cached.foreignCurrency());

		// The year split the model computes for the page, returned here too so the chat answer and
		// the rendered report can never disagree about it.
		BigDecimal gains = pnl.currentYear()
				.map(PnlReport.ByYear::grossGains).orElse(BigDecimal.ZERO);
		BigDecimal losses = pnl.currentYear()
				.map(PnlReport.ByYear::grossLosses).orElse(BigDecimal.ZERO);

		// Scaled here, not just in the template. The total is a sum of gains whose cost per share came from
		// a DECIMAL128 division, so it carries thirty-odd decimals — the rendered report rounds them away
		// and this return value did not, leaving the chat backend quoting fractions of a cent.
		return new BuiltPnl(report.sales().size(), report.unmatched().size(),
				report.total().setScale(2, RoundingMode.HALF_UP).toPlainString(),
				gains.setScale(2, RoundingMode.HALF_UP).toPlainString(),
				losses.setScale(2, RoundingMode.HALF_UP).toPlainString(),
				report.currency(),
				report.enrichedSales() > 0
						? report.grossBeforeWithholding().setScale(2, RoundingMode.HALF_UP)
								.toPlainString()
						: null,
				report.enrichedSales() > 0
						? report.knownTax().setScale(2, RoundingMode.HALF_UP).toPlainString()
						: null,
				report.enrichedSales(),
				// Taken off the same rows the page renders, for the same reason the year split
				// above is: the chat answer and the report must not be able to disagree.
				Period.from(pnl.current(Granularity.DAY)),
				Period.from(pnl.current(Granularity.WEEK)),
				Period.from(pnl.current(Granularity.MONTH)),
				Period.from(pnl.current(Granularity.YEAR)), this.ingest.asOf(IngestDataset.TRANSACTIONS));
	}

	/**
	 * The volume report as chat reads it: the file, and the report date's own day, week, month and
	 * year, each null where nothing traded — the same rows the page renders.
	 *
	 * @param settledOnly sales counted at settled cash because their tax detail has not arrived
	 * @param foreignCurrency trades left out because their currency is not the report's
	 * @param dataAsOf when the trades were last read from the broker
	 */
	public record BuiltVolume(int trades, String currency, long settledOnly,
			long foreignCurrency, VolumePeriod today, VolumePeriod thisWeek,
			VolumePeriod thisMonth, VolumePeriod thisYear, String dataAsOf) {
	}

	/** One period's figures, already rounded by the report; volume is bought plus sold. */
	public record VolumePeriod(String key, String volume, String bought, String sold,
			int trades) {

		static VolumePeriod from(Optional<VolumeReport.ByPeriod> period) {
			return period.map(row -> new VolumePeriod(row.key(), row.volume().toPlainString(),
							row.bought().toPlainString(), row.sold().toPlainString(),
							row.trades()))
					.orElse(null);
		}
	}

	/**
	 * @param path the one rolling file, or null when the run wires no writer
	 * @param unavailable why nothing was written, or null when it was
	 */
	public record BuiltReaction(int events, String unavailable) {
	}

	@McpTool(name = "report_earnings_reaction",
			description = "How many earnings events the earnings reaction report measures now — the price change 1, 5, 10, "
					+ "20, 30 and 90 trading days after each stored earnings report, held and watched "
					+ "names. The report itself is the console's Earnings reaction page. "
					+ "Built from the stored calendar and stored daily bars: no broker read, "
					+ "no market-data request.")
	public BuiltReaction buildEarningsReactionReport() {
		if (Objects.isNull(this.reactions)) {
			return new BuiltReaction(0, "No earnings reaction report is wired in this run.");
		}
		return new BuiltReaction(this.reactions.events(), null);
	}

	@McpTool(name = "report_volume",
			description = "The trading volume figures — how much was bought and sold, per "
					+ "day, week, month and year — and returns today, this week, this month and "
					+ "this year. A buy counts at its amount, a sale at its value before withheld "
					+ "tax; volume is bought plus sold. Order fees are not counted. A null period "
					+ "means nothing traded in it. Built from the stored trades; no broker read.")
	public BuiltVolume buildVolumeReport() {
		PortfolioService.Stamp stamp = this.portfolio.stamp();
		TradeNormaliserService.CachedLedger cached = this.trades.cachedForLedger();

		LocalDate today = LocalDate.now(this.clock);
		VolumeReport volume = VolumeReport.from(today, LocalTime.now(this.clock),
				stamp.currency(), stamp.sessionMode(), stamp.agentMode(), cached, 0);
		return new BuiltVolume(volume.trades().size(), volume.currency(),
				volume.settledOnly(), volume.foreignCurrencyTrades(),
				VolumePeriod.from(volume.current(Granularity.DAY)),
				VolumePeriod.from(volume.current(Granularity.WEEK)),
				VolumePeriod.from(volume.current(Granularity.MONTH)),
				VolumePeriod.from(volume.current(Granularity.YEAR)), this.ingest.asOf(IngestDataset.TRANSACTIONS));
	}

	/**
	 * The projection as chat reads it: every figure the page shows, as scaled strings.
	 *
	 * @param unavailable why nothing past net contribution is stated, or null when it is
	 * @param breakdown lifetime P/L's parts, or null wherever lifetime P/L is
	 */
	public record BuiltProjection(String currency, String netContribution,
			String netContributionAllStatuses, boolean historyComplete, String historyFrom,
			String total, String cash, String lifetime, ProjectionBreakdown breakdown,
			String ratePercent, String rateReason,
			String monthlyContribution, List<ProjectionScenario> scenarios,
			List<ProjectionExclusion> excluded, List<String> notices, String unavailable, String dataAsOf) {
	}

	/**
	 * Lifetime P/L in parts that sum to it; {@code realized} is {@code report_pnl}'s own total.
	 *
	 * @param unavailable why the parts are not stated, or null when they are
	 */
	public record ProjectionBreakdown(String realized, String unrealized,
			String dividendsAndInterest, String taxBookings, String other, String unavailable) {
	}

	/** One scenario: where its rate came from — measured, zero or configured — and its horizons. */
	public record ProjectionScenario(String basis, String ratePercent,
			List<ProjectionHorizon> horizons) {
	}

	/** A horizon's value, or null with the month the scenario ran out. Never negative. */
	public record ProjectionHorizon(int months, String value, Integer depletedInMonth) {
	}

	public record ProjectionExclusion(String date, String kind, String amount,
			String description, String pattern) {
	}

	@McpTool(name = "report_projection",
			description = "Net contribution (cash paid in less cash taken out), the broker's total, "
					+ "lifetime P/L (the total less net contribution), the money-weighted annual "
					+ "return, and the total projected over each configured horizon at the measured "
					+ "rate, at zero and at any configured rate. Without monthlyContribution it "
					+ "assumes none, as the console's Projection page does; with one it returns "
					+ "the figures for that monthly amount. An extrapolation of "
					+ "past cash flows, pre-tax on unrealized gains — not a forecast and not advice; "
					+ "quote the notices with the figures. Lifetime P/L comes with its parts — "
					+ "realized (the same total report_pnl states), unrealized, dividends and "
					+ "interest, tax bookings, and other — which sum to it; quote them when the two "
					+ "reports are compared. Built from the stored snapshot and "
					+ "histories; it never reads the broker.")
	public BuiltProjection buildProjectionReport(
			@McpToolParam(description = "Amount added at the end of every month, e.g. \"500\"; "
					+ "negative for a monthly withdrawal. Omitted assumes none.", required = false) String monthlyContribution) {
		if (Objects.isNull(this.projection)) {
			throw new IllegalStateException("The projection is not wired in this run.");
		}
		BigDecimal monthly = null;
		if (StringUtils.hasText(monthlyContribution)) {
			try {
				monthly = new BigDecimal(monthlyContribution.strip());
			}
			catch (NumberFormatException ex) {
				throw new IllegalArgumentException("monthlyContribution (" + monthlyContribution
						+ ") is not a number; pass digits such as \"500\" or \"-200\".");
			}
		}
		LocalDate today = LocalDate.now(this.clock);
		ProjectionService.Generated generated = this.projection.generate(today, monthly);
		ProjectionCalculatorService.Projection result = generated.projection();

		ProjectionCalculatorService.Contribution contribution = result.contribution();
		return new BuiltProjection(result.currency(),
				plain(contribution.settled().net()),
				contribution.basesAgree() ? null : plain(contribution.allStatuses().net()),
				contribution.complete(),
				Objects.isNull(contribution.historyFrom()) ? null
						: contribution.historyFrom().toString(),
				plain(result.total()), plain(result.cash()), plain(result.lifetime()),
				Objects.isNull(result.breakdown()) ? null : new ProjectionBreakdown(
						plain(result.breakdown().realized()),
						plain(result.breakdown().unrealized()),
						plain(result.breakdown().income()),
						plain(result.breakdown().taxBookings()),
						plain(result.breakdown().other()), result.breakdown().unavailable()),
				Objects.isNull(result.rate().percent()) ? null
						: result.rate().percent().toPlainString(),
				result.rate().reason(),
				result.monthlyContribution().setScale(2, RoundingMode.HALF_UP).toPlainString(),
				result.scenarios().stream()
						.map(scenario -> new ProjectionScenario(
								scenario.basis().name().toLowerCase(Locale.ROOT),
								scenario.percent().toPlainString(),
								scenario.horizons().stream()
										.map(horizon -> new ProjectionHorizon(horizon.months(),
												plain(horizon.value()), horizon.depletedInMonth()))
										.toList()))
						.toList(),
				contribution.excluded().stream()
						.map(exclusion -> new ProjectionExclusion(exclusion.date().toString(),
								exclusion.kind().name(), plain(exclusion.amount()),
								exclusion.description(), exclusion.pattern()))
						.toList(),
				result.notices(), result.unavailable(),
				this.ingest.asOf(IngestDataset.SNAPSHOT, IngestDataset.TRANSACTIONS));
	}

	private static String plain(BigDecimal value) {
		return Objects.isNull(value) ? null
				: value.setScale(2, RoundingMode.HALF_UP).toPlainString();
	}

	public record BuiltMarket(int sections, String storedFor) {
	}

	/** What a market run supplied, as stored; the page adds the stored earnings dates when opened. */
	public record MarketFindings(String asOfNote, List<MarketReport.IndexLevel> indices,
			List<MarketReport.IndexLevel> megaCaps, List<MarketReport.StoryCard> movingMarkets,
			List<MarketReport.StoryCard> watchlistNews, String sentiment) {
	}

	@McpTool(name = "report_market",
			description = "Stores the daily market brief from research you supply: indices, core "
					+ "stocks, what is moving markets, watchlist news and sentiment. Upcoming "
					+ "earnings are added by the server from its stored calendar. Supply only what "
					+ "you actually researched, and omit the rest rather than estimating it.")
	public BuiltMarket buildMarketReport(
			@McpToolParam(description = "Index levels and their day move", required = false)
			List<MarketReport.IndexLevel> indices,
			@McpToolParam(description = "Core stock levels", required = false)
			List<MarketReport.IndexLevel> megaCaps,
			@McpToolParam(description = "Market-moving stories, each with a source", required = false)
			List<MarketReport.StoryCard> movingMarkets,
			@McpToolParam(description = "News on held and watchlist names, each with a source. Start "
					+ "every headline with the company's name; the card shows no other name", required = false)
			List<MarketReport.StoryCard> watchlistNews,
			@McpToolParam(description = "One paragraph on the day's tone", required = false)
			String sentiment,
			@McpToolParam(description = "One sentence, such as 'US markets are closed; prices are "
					+ "the close of 22 December, 16:00 New York'. Set it only when they are closed, so a "
					+ "past close is not presented as live", required = false) String asOfNote) {

		MarketFindings findings = new MarketFindings(asOfNote, indices, megaCaps, movingMarkets,
				watchlistNews, sentiment);
		ResearchEntity stored = this.research.store(ResearchKind.MARKET, findings,
				this.portfolio.stamp().agentMode());
		return new BuiltMarket(sectionCount(marketReport(findings, LocalDate.now(this.clock),
				stored.producedAt())), stored.day());
	}

	private MarketReport marketReport(MarketFindings found, LocalDate today, Instant producedAt) {
		return new MarketReport(today, LocalTime.ofInstant(producedAt, this.clock.getZone()),
				found.asOfNote(), found.indices(), found.megaCaps(), found.movingMarkets(),
				found.watchlistNews(), found.sentiment(), marketEarnings(today),
				Objects.isNull(this.calendar) ? null : this.calendarDays, calendarCaveat(today));
	}

	/** The stored market brief as a document; the earnings dates beside it are today's stored ones. */
	@Override
	public ReportDocument market(ResearchEntity stored) {
		MarketFindings found = this.research.read(stored, MarketFindings.class);
		return this.documents.of(marketReport(found, LocalDate.parse(stored.day()), stored.producedAt()));
	}

	/**
	 * Unreported dates of followed names inside the market window, soonest first.
	 *
	 * <p>Followed and held are read from the last sweep's record rather than the broker, so the
	 * market brief still costs no broker call. A record that predates those lists filters nothing
	 * and tags nothing, the way {@code earnings_calendar} reads it.
	 */
	private List<UpcomingEarnings> marketEarnings(LocalDate today) {
		if (Objects.isNull(this.calendar)) {
			return List.of();
		}
		Optional<EarningsCalendarRepository.Refresh> refresh = this.calendar.readRefresh();
		Set<String> followed = refresh.map(EarningsCalendarRepository.Refresh::sweptSymbols)
				.<Set<String>>map(HashSet::new).orElse(null);
		Set<String> held = refresh.filter(EarningsCalendarRepository.Refresh::knowsHeld)
				.<Set<String>>map(marker -> new HashSet<>(marker.heldSymbols())).orElse(null);
		Map<String, UpcomingEarnings> soonest = new LinkedHashMap<>();
		for (EarningsCalendarRepository.Entry entry
				: this.calendar.inRange(today, today.plusDays(this.calendarDays))) {
			// Reported since is still to come on the brief's own day, when an older brief is opened.
			if ((entry.reported() && !entry.date().isAfter(today))
					|| (Objects.nonNull(followed) && !followed.contains(entry.symbol()))) {
				continue;
			}
			UpcomingEarnings row = new UpcomingEarnings(entry.isin(), entry.name(), entry.date(),
					entry.time(), Objects.isNull(held) ? null : held.contains(entry.symbol()));
			soonest.merge(entry.isin(), row, (a, b) -> a.date().isAfter(b.date()) ? b : a);
		}
		return UpcomingEarnings.soonestFirst(soonest.values());
	}

	private static int sectionCount(MarketReport report) {
		int sections = 0;
		sections += report.hasIndices() ? 1 : 0;
		sections += report.hasMegaCaps() ? 1 : 0;
		sections += report.hasMovingMarkets() ? 1 : 0;
		sections += report.hasWatchlistNews() ? 1 : 0;
		sections += report.hasSentiment() ? 1 : 0;
		// Researched sections only: the stored calendar's dates are added whatever was found.
		return sections;
	}

	/**
	 * One instrument's research, as a caller supplies it.
	 *
	 * <p>{@code news} and {@code nextEarnings} are both optional and marked so. The schema generated from
	 * a record makes every component required, and the validator counts an explicit null as absent — so a
	 * holding with news but no <em>confirmed</em> earnings date failed the whole brief's validation.
	 *
	 * <p>The instruction everywhere else is never to guess a date; the schema made guessing the only way.
	 */
	public record Research(
			@McpToolParam(description = "ISIN of the holding this research is about", required = true)
			String isin,
			@McpToolParam(description = "Recent material news, each with a source URL", required = false)
			List<Headline> news,
			@McpToolParam(description = "Next earnings date, ISO, shown with that name's news. "
					+ "Omit unless confirmed — it is better absent than guessed.",
					required = false)
			String nextEarnings) {
	}

	/** @param url every item is attributable; one without a source is not reportable */
	public record Headline(String headline, String source, String url,
			@McpToolParam(description = "POSITIVE, NEGATIVE or NEUTRAL: what the news means for the company. "
					+ "NEUTRAL when mixed or unclear", required = false)
			String sentiment) {
	}

	public record BuiltReport(String type, int holdings, boolean researchIncluded, String storedFor) {
	}

	@McpTool(name = "report_portfolio",
			description = "Stores the portfolio brief's research. The console's Portfolio brief page "
					+ "lists it by day, each name beside that day's stored price change; the holdings "
					+ "and earnings dates are on its Portfolio overview page. Supply research only for "
					+ "news. Omit it entirely and the run is stored all the same, saying none was supplied.")
	public BuiltReport buildPortfolioReport(
			@McpToolParam(description = "Per-instrument news. Optional — omit if you have not "
					+ "researched it.", required = false)
			List<Research> research) {

		PortfolioService.Snapshot current = this.portfolio.snapshot();
		ResearchEntity stored = this.research.store(ResearchKind.PORTFOLIO,
				new PortfolioFindings(Objects.isNull(research) ? List.of() : research),
				current.agentMode());
		return new BuiltReport("portfolio", current.verdicts().size(),
				!CollectionUtils.isEmpty(research), stored.day());
	}

	/** What a portfolio run supplied, as stored. */
	public record PortfolioFindings(List<Research> research) {
	}

	/** One run's research as stored, biggest mover first; the moves are the store's, never the model's. */
	@Override
	public ReportDocument portfolio(ResearchEntity stored) {
		LocalDate day = LocalDate.parse(stored.day());
		List<Research> supplied = this.research.read(stored, PortfolioFindings.class).research();
		// A model may send one entry per headline; a name is one card, under one cap.
		Collection<Research> research = supplied.stream()
				.filter(entry -> Objects.nonNull(entry) && Objects.nonNull(entry.isin()))
				.map(entry -> new Research(entry.isin(), Objects.requireNonNullElse(entry.news(), List.of()),
						Objects.isNull(nextReport(entry, day)) ? null : entry.nextEarnings()))
				.filter(entry -> !entry.news().isEmpty() || Objects.nonNull(entry.nextEarnings()))
				.collect(Collectors.toMap(Research::isin, Function.identity(), ReportTools::merged,
						LinkedHashMap::new))
				.values();
		PriceWindowService.DayMoves moves = Objects.isNull(this.prices) ? PriceWindowService.DayMoves.NONE
				: this.prices.movesOn(research.stream().map(Research::isin).toList(), day);
		Map<String, String> names = this.names.get();
		List<PortfolioBrief.Item> items = research.stream()
				.map(entry -> new PortfolioBrief.Item(entry.isin(), names.getOrDefault(entry.isin(), entry.isin()),
						moves.percents().get(entry.isin()), news(entry), nextReport(entry, day)))
				.sorted(Comparator.comparing(item -> Objects.isNull(item.move()) ? BigDecimal.ONE.negate()
						: item.move().abs(), Comparator.reverseOrder()))
				.toList();
		return this.documents.of(new PortfolioBrief(day,
				LocalDateTime.ofInstant(stored.producedAt(), this.clock.getZone()), stored.model(),
				!supplied.isEmpty(), moves.from(), items));
	}

	private static Research merged(Research first, Research second) {
		return new Research(first.isin(), Stream.concat(first.news().stream(), second.news().stream()).toList(),
				Objects.isNull(first.nextEarnings()) ? second.nextEarnings() : first.nextEarnings());
	}

	/** A date before the run's own day is the last report, not the next one. */
	private static LocalDate nextReport(Research entry, LocalDate day) {
		LocalDate date = parseDate(entry.nextEarnings());
		return Objects.isNull(date) || date.isBefore(day) ? null : date;
	}

	/** Capped here: an instruction to a model is not a limit. */
	private List<PortfolioBrief.NewsItem> news(Research entry) {
		return entry.news().stream()
				.map(item -> new PortfolioBrief.NewsItem(item.headline(), item.source(), item.url(),
						NewsSentiment.of(item.sentiment())))
				.limit(Math.max(0, this.maxNews.getAsInt())).toList();
	}

	/** The account as last read, every figure the store's. */
	@Override
	public ReportDocument overview() {
		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();
		LocalDate today = LocalDate.now(this.clock);
		// Neither broker response carries a previous close, so without this the headline day change
		// reads "—" however many rows are priced. It used to cost one quote per name — most of a
		// hundred calls a brief; the store answers it for nothing, so it is no longer conditional.
		PriceWindowService.PriceView view =
				priceView(snapshot.holdings(), snapshot.watchlist(), today);
		var holdings = withCloses(snapshot.holdings(), view);
		var watched = withDayChange(snapshot.watchlist(), view);
		snapshot = new PortfolioService.Snapshot(snapshot.sessionMode(), snapshot.agentMode(),
				snapshot.currency(), snapshot.verdicts(), holdings, watched, snapshot.issues(),
				snapshot.totalValue(), snapshot.cash(), snapshot.brokerCalls());
		var watchlist = snapshot.watchlist();

		PortfolioReport report = new PortfolioReport(today, snapshot.currency(),
				snapshot.sessionMode(), snapshot.agentMode(),
				snapshot.totalValue(), snapshot.cash(), snapshot.unrealisedAbsolute(),
				snapshot.unrealisedPercent(),
				snapshot.actionable(), snapshot.verdicts(), snapshot.issues(),
				LocalTime.now(this.clock), snapshot.brokerCalls(),
				snapshot.dayChangeAbsolute(), snapshot.dayChangePercent(), watchlist,
				pricesFor(holdings, watched, view),
				// Carried onto the report so a rendered brief keeps the columns it was written
				// with, whatever the configuration says afterwards.
				Objects.isNull(this.prices) ? List.of() : this.prices.windows(),
				Objects.isNull(this.prices) ? List.of() : this.prices.defaultWindowKeys(),
				upcoming(snapshot.holdings(), watchlist, today),
				Objects.isNull(this.calendar) ? null : this.calendarDays,
				calendarCaveat(today));

		collectLogos(snapshot.verdicts(), watchlist);
		return this.documents.of(report);
	}

	/**
	 * The soonest unreported date per held or watched name inside the window, from the store.
	 *
	 * <p>Rows for a name no longer followed are left out: the store keeps them for five years.
	 */
	private List<UpcomingEarnings> upcoming(List<Holding> holdings, List<WatchItem> watchlist,
			LocalDate today) {
		if (Objects.isNull(this.calendar)) {
			return List.of();
		}
		LocalDate end = today.plusDays(this.calendarDays);
		Map<String, String> held = new LinkedHashMap<>();
		holdings.forEach(holding -> held.put(holding.isin(), holding.name()));
		Map<String, String> watched = new LinkedHashMap<>();
		watchlist.forEach(item -> watched.put(item.isin(), item.name()));
		Map<String, UpcomingEarnings> soonest = new LinkedHashMap<>();
		for (EarningsCalendarRepository.Entry entry : this.calendar.inRange(today, end)) {
			boolean isHeld = held.containsKey(entry.isin());
			if (entry.reported() || (!isHeld && !watched.containsKey(entry.isin()))) {
				continue;
			}
			String name = isHeld ? held.get(entry.isin()) : watched.get(entry.isin());
			UpcomingEarnings row = new UpcomingEarnings(entry.isin(),
					StringUtils.hasText(name) ? name : entry.name(), entry.date(), entry.time(), isHeld);
			soonest.merge(entry.isin(), row, (a, b) -> a.date().isAfter(b.date()) ? b : a);
		}
		return UpcomingEarnings.soonestFirst(soonest.values());
	}

	/**
	 * Why an empty or short list may not be the whole window, or null when the last sweep saw it all.
	 *
	 * <p>A name the provider did not answer for has no rows, which reads exactly like a quiet name.
	 */
	private String calendarCaveat(LocalDate today) {
		if (Objects.isNull(this.calendar)) {
			return null;
		}
		Optional<EarningsCalendarRepository.Refresh> refresh = this.calendar.readRefresh();
		if (refresh.isEmpty()) {
			return "The earnings calendar has not been swept yet, so dates may be missing.";
		}
		List<String> missing = Stream.of(refresh.get().failedSymbols(),
						refresh.get().unreachableSymbols())
				.filter(Objects::nonNull).flatMap(List::stream).distinct().sorted().toList();
		if (!missing.isEmpty()) {
			return "The last calendar sweep could not read " + missing.size() + " name(s), so their "
					+ "dates may be missing: " + String.join(", ", missing) + ".";
		}
		LocalDate coveredTo = refresh.get().coveredTo();
		if (Objects.isNull(coveredTo) || coveredTo.isBefore(today.plusDays(this.calendarDays))) {
			return Objects.isNull(coveredTo) ? "The last calendar sweep saw no dates at all."
					: "The last calendar sweep saw dates only to " + coveredTo + ".";
		}
		return null;
	}

	/** An unparseable date is absent, never guessed into something plausible. */
	private static LocalDate parseDate(String value) {
		if (!StringUtils.hasText(value)) {
			return null;
		}
		try {
			return LocalDate.parse(value.strip());
		}
		catch (DateTimeParseException ex) {
			return null;
		}
	}
}
