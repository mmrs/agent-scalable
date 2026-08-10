package capital.scalable.agent.mcp;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliser;
import capital.scalable.agent.engine.service.RealizedLedger;
import capital.scalable.agent.portfolio.PortfolioService;
import capital.scalable.agent.reports.service.MarketReport;
import capital.scalable.agent.reports.service.PnlReport;
import capital.scalable.agent.reports.service.PortfolioReport;
import capital.scalable.agent.reports.service.ReportArchive;
import capital.scalable.agent.reports.model.ReportFindings;
import capital.scalable.agent.reports.service.ReportRenderer;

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

	private final capital.scalable.agent.market.client.LogoCache logos;

	/** Null when no chat channel is configured — the reports still build, they just cannot be sent. */
	private final capital.scalable.agent.chat.service.AlertDelivery delivery;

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
			capital.scalable.agent.market.client.LogoCache logos) {
		this(portfolio, renderer, archive, clock, client, trades, ledger, logos, null);
	}

	public ReportTools(PortfolioService portfolio, ReportRenderer renderer, ReportArchive archive,
			java.time.Clock clock, ScClient client, TradeNormaliser trades, RealizedLedger ledger,
			capital.scalable.agent.market.client.LogoCache logos,
			capital.scalable.agent.chat.service.AlertDelivery delivery) {
		this.portfolio = portfolio;
		this.renderer = renderer;
		this.archive = archive;
		this.clock = clock;
		this.client = client;
		this.trades = trades;
		this.ledger = ledger;
		this.logos = logos;
		this.delivery = delivery;
	}

	/** What became of a report asked for in chat. */
	public record SentReport(String kind, String file, int sent, int failed, String reason) {
	}

	@McpTool(name = "send_report",
			description = "Sends an already-built report to the configured chat as an HTML file. "
					+ "Names a kind — portfolio, pnl or market — and sends that kind's newest "
					+ "report, or the one for a given date. Build the report first if none exists; "
					+ "this only sends what is already on disk.")
	public SentReport sendReport(
			@McpToolParam(description = "\"portfolio\", \"pnl\" or \"market\"", required = true)
			String kind,
			@McpToolParam(description = "ISO date such as 2026-08-10. Omitted sends the newest "
					+ "report of that kind.", required = false) String date) {

		ReportArchive.Kind chosen;
		try {
			chosen = ReportArchive.Kind.valueOf(
					(kind == null ? "" : kind.strip()).toUpperCase(java.util.Locale.ROOT));
		}
		catch (IllegalArgumentException ex) {
			return new SentReport(kind, null, 0, 0,
					"No such report kind. Use portfolio, pnl or market.");
		}
		if (this.delivery == null) {
			return new SentReport(chosen.name().toLowerCase(java.util.Locale.ROOT), null, 0, 0,
					"No delivery channel is configured.");
		}

		List<ReportArchive.Stored> stored = this.archive.list(chosen);
		if (stored.isEmpty()) {
			return new SentReport(chosen.name().toLowerCase(java.util.Locale.ROOT), null, 0, 0,
					"No " + chosen.name().toLowerCase(java.util.Locale.ROOT)
							+ " report has been built yet. Build it first, then send it.");
		}

		// A named date is matched against the archive's own filename for that day, so the date the
		// user means and the file that is sent cannot drift apart.
		ReportArchive.Stored pick = stored.get(0);
		if (date != null && !date.isBlank()) {
			String wanted;
			try {
				wanted = this.archive.filenameFor(chosen, LocalDate.parse(date.strip()));
			}
			catch (java.time.format.DateTimeParseException ex) {
				return new SentReport(chosen.name().toLowerCase(java.util.Locale.ROOT), null, 0, 0,
						"Not a date: " + date + ". Use 2026-08-10.");
			}
			pick = stored.stream().filter(s -> s.name().equals(wanted)).findFirst().orElse(null);
			if (pick == null) {
				return new SentReport(chosen.name().toLowerCase(java.util.Locale.ROOT), null, 0, 0,
						"No " + chosen.name().toLowerCase(java.util.Locale.ROOT)
								+ " report for " + date.strip() + ".");
			}
		}

		var result = this.delivery.deliverReport(pick.path(), "📄 <b>" + escape(pick.name()) + "</b>");
		return new SentReport(chosen.name().toLowerCase(java.util.Locale.ROOT), pick.name(),
				result.sent(), result.failed(), result.failed() > 0 ? "delivery failed" : "ok");
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	/**
	 * Held positions with a previous close attached, so the brief's day change can be computed.
	 *
	 * <p>The aggregation itself is left to {@code Snapshot}, which already knows to report nothing
	 * rather than sum the priced rows and call the total today's move. This only supplies the
	 * field it was missing.
	 */
	private List<capital.scalable.agent.engine.model.Holding> withCloses(
			List<capital.scalable.agent.engine.model.Holding> holdings) {
		List<capital.scalable.agent.engine.model.Holding> out = new java.util.ArrayList<>();
		for (var held : holdings) {
			java.math.BigDecimal close = held.previousClose() == null ? quoteClose(held.isin(),
					held.price()) : held.previousClose();
			out.add(close == null ? held : new capital.scalable.agent.engine.model.Holding(
					held.isin(), held.name(), held.ticker(), held.quantity(), held.price(),
					held.averageCost(), held.currency(), close, held.reportedValue()));
		}
		return List.copyOf(out);
	}

	/** One quote, reduced to the close it implies. Null on any failure — a blank cell, not a stop. */
	private java.math.BigDecimal quoteClose(String isin, java.math.BigDecimal price) {
		try {
			return new capital.scalable.agent.broker.service.Normaliser().previousCloseFromQuote(
					this.client.run("broker quote", Map.of("isin", isin)), price);
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	/**
	 * Watchlist items with a previous close attached, one quote call at a time.
	 *
	 * <p>Only reachable behind {@code agent.reports.watchlist-day-change}, because this is the
	 * expensive path: the watchlist response carries no close, so the figure costs a call per
	 * name. A name whose quote fails or says nothing is returned unchanged rather than dropped —
	 * a missing day change is a blank cell, and losing the row would lose the price with it.
	 */
	private List<capital.scalable.agent.engine.model.WatchItem> withDayChange(
			List<capital.scalable.agent.engine.model.WatchItem> watchlist) {
		List<capital.scalable.agent.engine.model.WatchItem> out = new java.util.ArrayList<>();
		for (var item : watchlist) {
			// One unquotable name must not cost the whole table.
			java.math.BigDecimal close = quoteClose(item.isin(), item.price());
			out.add(close == null ? item : new capital.scalable.agent.engine.model.WatchItem(
					item.isin(), item.name(), item.ticker(), item.price(), item.currency(),
					item.staleQuote(), close));
		}
		return List.copyOf(out);
	}

	/**
	 * Logos for everything the brief draws a row for.
	 *
	 * <p>Watchlist ISINs are included, not only held ones: the two tables sit on one page, and a
	 * logo column that fills in for half of it reads as a rendering fault rather than as a
	 * distinction between the halves.
	 */
	private java.util.Map<String, String> logosFor(
			List<capital.scalable.agent.engine.model.Verdict> holdings,
			List<capital.scalable.agent.engine.model.WatchItem> watchlist) {
		if (this.logos == null || this.client.isOffline()) {
			return java.util.Map.of();
		}
		java.util.Map<String, String> out = new java.util.HashMap<>();
		for (var watched : watchlist) {
			this.logos.dataUriFor(watched.isin()).ifPresent(uri -> out.put(watched.isin(), uri));
		}
		for (capital.scalable.agent.engine.model.Verdict holding : holdings) {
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
		// Measured across both the snapshot and the history walk. The trade history is paged, so
		// this report's cost is not a constant — it grows with the account — and the dateline is
		// where that is visible.
		long before = this.client.invocationCount();
		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();
		RealizedLedger.Report report = this.ledger.compute(
				this.trades.fetch(this.client), snapshot.currency());
		long spent = this.client.invocationCount() - before;

		LocalDate today = LocalDate.now(this.clock);
		PnlReport pnl = PnlReport.from(today, java.time.LocalTime.now(this.clock),
				snapshot.sessionMode(), snapshot.agentMode(), report, spent);

		String path = this.archive.write(ReportArchive.Kind.PNL, today, this.renderer.render(pnl))
				.toString();

		// Scaled here, not just in the template. The total is a sum of gains whose cost per share
		// came from a DECIMAL128 division, so it carries thirty-odd decimals — the rendered report
		// rounds them away and this return value did not, leaving the chat backend to quote a
		// figure in fractions of a cent.
		return new BuiltPnl(path, report.sales().size(), report.unmatched().size(),
				report.total().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(),
				report.currency());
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
		MarketReport report = new MarketReport(today, java.time.LocalTime.now(this.clock), asOfNote,
				indices, megaCaps, movingMarkets, watchlistNews, sentiment, upcomingEarnings);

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

	/**
	 * One instrument's research, as a caller supplies it.
	 *
	 * <p>{@code news} and {@code nextEarnings} are both optional and marked so. The schema
	 * generated from a record makes every component required by default, and the validator counts
	 * an explicit null as absent — so a holding with news but no <em>confirmed</em> earnings date
	 * could not be submitted at all, and the whole brief failed validation. The instruction
	 * everywhere else is never to guess a date; the schema made guessing the only way through.
	 */
	public record Research(
			@McpToolParam(description = "ISIN of the holding this research is about", required = true)
			String isin,
			@McpToolParam(description = "Recent material news, each with a source URL", required = false)
			List<Headline> news,
			@McpToolParam(description = "Next earnings date, ISO. Omit unless confirmed — it is "
					+ "better absent than guessed.", required = false)
			String nextEarnings) {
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
		// Holdings are enriched as well as watched names, and for the same reason: neither broker
		// response carries a previous close, so without this the brief's headline day change reads
		// "—" however many rows are priced. Enriched here rather than in PortfolioService because
		// the monitor takes a snapshot every minute and must not pay for it.
		if (this.archive.watchlistDayChange()) {
			// Counted, not estimated, and added to the snapshot's own tally. The dateline states
			// this number so a reader can judge what the brief cost; enriching afterwards without
			// counting made it say five where it had spent ninety.
			long before = this.client.invocationCount();
			var holdings = withCloses(snapshot.holdings());
			var watched = withDayChange(snapshot.watchlist());
			long spent = this.client.invocationCount() - before;

			snapshot = new PortfolioService.Snapshot(snapshot.sessionMode(), snapshot.agentMode(),
					snapshot.currency(), snapshot.verdicts(), holdings, watched, snapshot.issues(),
					snapshot.totalValue(), snapshot.cash(), snapshot.brokerCalls() + spent);
		}
		var watchlist = snapshot.watchlist();

		PortfolioReport report = new PortfolioReport(today, snapshot.currency(),
				snapshot.sessionMode(), snapshot.agentMode(),
				snapshot.totalValue(), snapshot.cash(), snapshot.unrealisedAbsolute(),
				snapshot.unrealisedPercent(),
				snapshot.actionable(), snapshot.verdicts(), snapshot.issues(),
				findings, findings.isEmpty(),
				java.time.LocalTime.now(this.clock), snapshot.brokerCalls(),
				snapshot.dayChangeAbsolute(), snapshot.dayChangePercent(), watchlist);

		String path = this.archive
				.write(ReportArchive.Kind.PORTFOLIO, today,
						this.renderer.render(report, logosFor(snapshot.verdicts(), watchlist),
								this.archive.watchlistDayChange()))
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
