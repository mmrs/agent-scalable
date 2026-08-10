package capital.scalable.agent.mcp;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import capital.scalable.agent.broker.ScClient;
import capital.scalable.agent.broker.TradeNormaliser;
import capital.scalable.agent.engine.RealizedLedger;
import capital.scalable.agent.portfolio.PortfolioService;
import capital.scalable.agent.reports.MarketReport;
import capital.scalable.agent.reports.PnlReport;
import capital.scalable.agent.reports.PortfolioReport;
import capital.scalable.agent.reports.ReportArchive;
import capital.scalable.agent.reports.ReportFindings;
import capital.scalable.agent.reports.ReportRenderer;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;

/**
 * Building and finding reports.
 *
 * <p>The caller supplies research and nothing else. Every figure comes from the engine, and the
 * template is neither supplied nor reachable — so a report cannot contain a number the caller
 * chose, and cannot be restyled into something that looks official but is not (design D9).
 */
public class ReportTools {

	private final PortfolioService portfolio;

	private final ReportRenderer renderer;

	private final ReportArchive archive;

	private final java.time.Clock clock;

	private final ScClient client;

	private final TradeNormaliser trades;

	private final RealizedLedger ledger;

	private final capital.scalable.agent.market.LogoCache logos;

	public ReportTools(PortfolioService portfolio, ReportRenderer renderer, ReportArchive archive,
			java.time.Clock clock, ScClient client, TradeNormaliser trades, RealizedLedger ledger) {
		this(portfolio, renderer, archive, clock, client, trades, ledger, null);
	}

	/**
	 * @param logos embedded per-holding logos for the brief, or null to render without them —
	 *     which is also what a fixture run gets, since fetching a logo is a network call and
	 *     offline means none happen
	 */
	public ReportTools(PortfolioService portfolio, ReportRenderer renderer, ReportArchive archive,
			java.time.Clock clock, ScClient client, TradeNormaliser trades, RealizedLedger ledger,
			capital.scalable.agent.market.LogoCache logos) {
		this.portfolio = portfolio;
		this.renderer = renderer;
		this.archive = archive;
		this.clock = clock;
		this.client = client;
		this.trades = trades;
		this.ledger = ledger;
		this.logos = logos;
	}

	private java.util.Map<String, String> logosFor(List<capital.scalable.agent.engine.Verdict> holdings) {
		if (this.logos == null || this.client.isOffline()) {
			return java.util.Map.of();
		}
		java.util.Map<String, String> out = new java.util.HashMap<>();
		for (capital.scalable.agent.engine.Verdict holding : holdings) {
			this.logos.dataUriFor(holding.isin()).ifPresent(uri -> out.put(holding.isin(), uri));
		}
		return out;
	}

	public record BuiltPnl(String path, int sales, int unmatched, String total, String currency) {
	}

	@McpTool(name = "build_pnl_report",
			description = "Writes the realized profit-and-loss report: every sale matched FIFO "
					+ "against the oldest open purchases, fees included. Sales with no matching "
					+ "purchase are reported separately and excluded from the total, never given "
					+ "an invented cost basis.")
	public BuiltPnl buildPnlReport() {
		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();
		RealizedLedger.Report report = this.ledger.compute(
				this.trades.fetch(this.client), snapshot.currency());

		LocalDate today = LocalDate.now(this.clock);
		PnlReport pnl = PnlReport.from(today, snapshot.sessionMode(), snapshot.agentMode(), report);

		String path = this.archive.write(ReportArchive.Kind.PNL, today, this.renderer.render(pnl))
				.toString();

		return new BuiltPnl(path, report.sales().size(), report.unmatched().size(),
				report.total().toPlainString(), report.currency());
	}

	public record BuiltMarket(String path, int sections) {
	}

	@McpTool(name = "build_market_report",
			description = "Writes the daily market brief from research you supply: indices, core "
					+ "stocks, what is moving markets, watchlist news, sentiment and upcoming "
					+ "earnings. Nothing here is computed by the server — supply only what you "
					+ "actually researched, and omit the rest rather than estimating it.")
	public BuiltMarket buildMarketReport(
			@McpToolParam(description = "Index levels and their day move", required = false)
			List<MarketReport.IndexLevel> indices,
			@McpToolParam(description = "Core stock levels", required = false)
			List<MarketReport.IndexLevel> megaCaps,
			@McpToolParam(description = "Market-moving stories, each with a source", required = false)
			List<MarketReport.StoryCard> movingMarkets,
			@McpToolParam(description = "News on watchlist names, each with a source", required = false)
			List<MarketReport.StoryCard> watchlistNews,
			@McpToolParam(description = "One paragraph on the day's tone", required = false)
			String sentiment,
			@McpToolParam(description = "Upcoming earnings; mark confirmed=false when the date is "
					+ "not confirmed", required = false)
			List<MarketReport.EarningsEntry> upcomingEarnings,
			@McpToolParam(description = "Set when markets were closed, so a stale close is not "
					+ "presented as live", required = false) String asOfNote) {

		LocalDate today = LocalDate.now(this.clock);
		MarketReport report = new MarketReport(today, asOfNote, indices, megaCaps, movingMarkets,
				watchlistNews, sentiment, upcomingEarnings);

		String path = this.archive.write(ReportArchive.Kind.MARKET, today,
				this.renderer.render(report)).toString();

		return new BuiltMarket(path, sectionCount(report));
	}

	private static int sectionCount(MarketReport report) {
		int sections = 0;
		sections += report.hasIndices() ? 1 : 0;
		sections += report.hasMegaCaps() ? 1 : 0;
		sections += report.hasMovingMarkets() ? 1 : 0;
		sections += report.hasWatchlistNews() ? 1 : 0;
		sections += report.hasSentiment() ? 1 : 0;
		sections += report.confirmedEarnings().isEmpty() ? 0 : 1;
		return sections;
	}

	/** One instrument's research, as a caller supplies it. */
	public record Research(String isin, List<Headline> news, String nextEarnings) {
	}

	/** @param url every item is attributable; one without a source is not reportable */
	public record Headline(String headline, String source, String url) {
	}

	public record BuiltReport(String path, String type, int holdings, boolean researchIncluded) {
	}

	@McpTool(name = "build_portfolio_report",
			description = "Writes the portfolio brief to disk and returns its path. Figures come "
					+ "from the engine; supply research only for news and earnings dates. Omit "
					+ "research entirely and the brief still renders, stating the omission.")
	public BuiltReport buildPortfolioReport(
			@McpToolParam(description = "Per-instrument news and earnings dates. Optional — omit "
					+ "if you have not researched them.", required = false)
			List<Research> research) {

		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();
		ReportFindings findings = toFindings(research, this.archive.maxNewsPerInstrument());
		LocalDate today = LocalDate.now(this.clock);

		PortfolioReport report = new PortfolioReport(today, snapshot.currency(),
				snapshot.sessionMode(), snapshot.agentMode(),
				snapshot.totalValue(), snapshot.cash(), snapshot.unrealisedAbsolute(),
				snapshot.unrealisedPercent(),
				snapshot.actionable(), snapshot.verdicts(), snapshot.issues(),
				findings, findings.isEmpty(),
				java.time.LocalTime.now(this.clock), snapshot.brokerCalls(),
				snapshot.dayChangeAbsolute(), snapshot.dayChangePercent(), snapshot.watchlist());

		String path = this.archive
				.write(ReportArchive.Kind.PORTFOLIO, today,
						this.renderer.render(report, logosFor(snapshot.verdicts())))
				.toString();

		return new BuiltReport(path, "portfolio", snapshot.verdicts().size(), !findings.isEmpty());
	}

	public record StoredReport(String type, String name, String path, String modified) {
	}

	@McpTool(name = "list_reports",
			description = "Every report written so far, newest first, by type.")
	public List<StoredReport> listReports() {
		return java.util.Arrays.stream(ReportArchive.Kind.values())
				.flatMap(kind -> this.archive.list(kind).stream()
						.map(stored -> new StoredReport(kind.name().toLowerCase(java.util.Locale.ROOT),
								stored.name(), stored.path().toString(),
								stored.modified().toString())))
				.toList();
	}

	/**
	 * @param maxNews the configured ceiling per instrument, applied here rather than asked for.
	 *     Whoever researched the news is a model following a skill instruction, and an instruction
	 *     is not a limit — the previous system had this setting with nothing enforcing it, so the
	 *     number in configuration and the number in the brief were unrelated.
	 */
	private static ReportFindings toFindings(List<Research> research, int maxNews) {
		if (research == null || research.isEmpty()) {
			return ReportFindings.none();
		}
		Map<String, ReportFindings.InstrumentFindings> byIsin = new java.util.LinkedHashMap<>();
		for (Research entry : research) {
			if (entry == null || entry.isin() == null) {
				continue;
			}
			List<ReportFindings.NewsItem> news = entry.news() == null ? List.of()
					: entry.news().stream()
							.map(item -> new ReportFindings.NewsItem(item.headline(), item.source(),
									item.url()))
							.limit(Math.max(0, maxNews))
							.toList();
			byIsin.put(entry.isin(), new ReportFindings.InstrumentFindings(news, null,
					parseDate(entry.nextEarnings())));
		}
		return new ReportFindings(byIsin);
	}

	/** An unparseable date is absent, never guessed into something plausible. */
	private static LocalDate parseDate(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return LocalDate.parse(value.strip());
		}
		catch (java.time.format.DateTimeParseException ex) {
			return null;
		}
	}
}
