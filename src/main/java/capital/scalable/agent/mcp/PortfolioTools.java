package capital.scalable.agent.mcp;

import java.math.BigDecimal;
import java.util.List;

import capital.scalable.agent.engine.Verdict;
import capital.scalable.agent.portfolio.PortfolioService;
import capital.scalable.agent.schedule.MonitoringCoverage;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;

/**
 * The portfolio, as data.
 *
 * <p>Every figure here is computed by the engine and returned as a typed value. That is what makes
 * "never invent a number" structural rather than a promise: a caller receives fields, not a
 * rendered table it has to restate, so there is nothing to paraphrase incorrectly.
 *
 * <p>There is deliberately no tool that places an order, and none that establishes a session.
 * {@code SafetyPerimeterTest} enumerates this surface and fails if one ever appears.
 */
public class PortfolioTools {

	private final PortfolioService portfolio;

	private final MonitoringCoverage coverage;

	private final java.time.Clock clock;

	private final capital.scalable.agent.config.AgentProperties properties;

	public PortfolioTools(PortfolioService portfolio, MonitoringCoverage coverage,
			java.time.Clock clock, capital.scalable.agent.config.AgentProperties properties) {
		this.portfolio = portfolio;
		this.coverage = coverage;
		this.clock = clock;
		this.properties = properties;
	}

	/**
	 * The symbol to look this instrument up under, which is not always the broker's ticker.
	 *
	 * <p>The broker returns no ticker for most of this account — 7 of 8 held rows and every watched
	 * name in the fixtures — while the configuration carries a symbol for 78 instruments precisely
	 * so earnings and quotes can be fetched. Without this, a caller told to "use the ticker" falls
	 * back to searching on a company name, which is a far worse key: "Palantir Technologies"
	 * instead of PLTR. The skills already assumed the symbol reached them "via the config's
	 * instrument table"; it did not.
	 *
	 * <p>Reported beside {@code ticker} rather than replacing it. They are different facts — one is
	 * what the broker calls the instrument, the other is what a data provider does — and
	 * overwriting the first would also change the alert text, which is frozen against the previous
	 * system character for character.
	 */
	private HoldingVerdict describe(Verdict verdict) {
		return HoldingVerdict.of(verdict, researchSymbol(verdict.isin(), verdict.ticker()));
	}

	private String researchSymbol(String isin, String brokerTicker) {
		String symbol = this.properties.instrumentFor(isin).symbolOr(brokerTicker);
		return (symbol == null || symbol.isBlank()) ? null : symbol;
	}

	/**
	 * @param muted suppression is reported alongside the action, so a silenced rule never reads
	 *     as one that did not fire
	 */
	public record HoldingVerdict(
			String isin,
			String name,
			String ticker,
			String researchSymbol,
			String action,
			boolean muted,
			boolean actionable,
			BigDecimal quantity,
			BigDecimal price,
			BigDecimal averageCost,
			BigDecimal value,
			BigDecimal profitLossAbsolute,
			BigDecimal profitLossPercent,
			BigDecimal sellAt,
			BigDecimal buyAt,
			BigDecimal distancePercent,
			String toward) {

		static HoldingVerdict of(Verdict verdict, String researchSymbol) {
			return new HoldingVerdict(verdict.isin(), verdict.name(), verdict.ticker(),
					researchSymbol,
					verdict.action().name(), verdict.muted(), verdict.actionable(),
					verdict.quantity(), verdict.price(), verdict.averageCost(), verdict.value(),
					verdict.profitLossAbsolute(), verdict.profitLossPercent(),
					verdict.sellAt(), verdict.buyAt(), verdict.distancePercent(),
					verdict.toward().name());
		}
	}

	/**
	 * An instrument watched but not held.
	 *
	 * <p>No cost basis and no quantity, so there is no verdict to give and no profit to report —
	 * the only thing sayable is where the price is and what it did today.
	 */
	public record WatchedInstrument(
			String isin,
			String name,
			String ticker,
			String researchSymbol,
			BigDecimal price,
			String currency,
			BigDecimal dayChangePercent,
			boolean staleQuote) {

		static WatchedInstrument of(capital.scalable.agent.engine.WatchItem item,
				String researchSymbol) {
			return new WatchedInstrument(item.isin(), item.name(), item.ticker(), researchSymbol,
					item.price(), item.currency(), item.dayChangePercent(), item.staleQuote());
		}
	}

	/**
	 * @param issues positions the broker could not price, reported rather than silently dropped
	 * @param watchlist instruments watched but not held. Present because two skills instruct the
	 *     model to read it from here and research the names in it — without it they research only
	 *     holdings and silently drop everything the user asked to be told about, which looks
	 *     exactly like a complete answer.
	 * @param monitoringCurrent whether the monitor has actually been running; a status that omits
	 *     this reads as reassurance when the monitor has been dead for days
	 * @param monitoringSummary the same fact in a sentence, so a caller cannot report the verdicts
	 *     without also being handed how current they are
	 */
	public record PortfolioStatus(
			String sessionMode,
			String agentMode,
			String currency,
			List<HoldingVerdict> verdicts,
			List<HoldingVerdict> actionable,
			List<WatchedInstrument> watchlist,
			List<String> issues,
			boolean monitoringCurrent,
			String monitoringSummary) {
	}

	@McpTool(name = "get_portfolio_status",
			description = "Current holdings with a verdict for each — SELL, BUY or HOLD — against "
					+ "the configured thresholds. Read-only. Includes the broker session mode and "
					+ "any position that could not be evaluated.")
	public PortfolioStatus getPortfolioStatus() {
		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();
		MonitoringCoverage.Coverage cover = this.coverage.at(this.clock.instant());
		return new PortfolioStatus(
				snapshot.sessionMode().label(),
				snapshot.agentMode(),
				snapshot.currency(),
				snapshot.verdicts().stream().map(this::describe).toList(),
				snapshot.actionable().stream().map(this::describe).toList(),
				snapshot.watchlist().stream()
						.map(item -> WatchedInstrument.of(item,
								researchSymbol(item.isin(), item.ticker())))
						.toList(),
				snapshot.issues(),
				cover.current(),
				cover.summary());
	}

	@McpTool(name = "explain_verdict",
			description = "Why one holding is SELL, BUY or HOLD: its cost basis, current price, "
					+ "the thresholds that applied, and how far it is from the line that matters.")
	public HoldingVerdict explainVerdict(
			@McpToolParam(description = "ISIN, ticker, or part of the instrument name",
					required = true) String instrument) {
		return this.portfolio.snapshot().find(instrument)
				.map(this::describe)
				// Not found is stated, never answered with a guess about a different holding.
				.orElseThrow(() -> new IllegalArgumentException(
						"Nothing held matching '" + instrument + "'."));
	}
}
