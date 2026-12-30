package capital.scalable.agent.mcp;

import capital.scalable.agent.ingest.service.IngestStateService;
import capital.scalable.agent.ingest.model.IngestDataset;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Clock;
import java.util.stream.Stream;
import java.util.List;
import java.util.Objects;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.config.LadderProperties;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Run;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.RealertLadderService;
import capital.scalable.agent.ingest.service.AccountValueBackfillService;
import capital.scalable.agent.ingest.service.PriceBackfillService;
import capital.scalable.agent.ingest.service.CashFlowBackfillService;
import capital.scalable.agent.cash.service.CashFlowService;
import capital.scalable.agent.ingest.service.IncomeBackfillService;
import capital.scalable.agent.ingest.service.IngestBackfillService;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.service.MonitoringCoverageService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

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
@RequiredArgsConstructor
@Service
public class PortfolioTools {

	private final PortfolioService portfolio;

	private final MonitoringCoverageService coverage;

	private final Clock clock;

	private final InstrumentSettings instruments;

	private final AlertStateRepository alertState;

	private final LiveSettings settings;

	private final RealertLadderService ladder;

	private final PriceBackfillService backfill;

	private final IncomeBackfillService incomeBackfill;

	private final CashFlowBackfillService cashBackfill;

	private final CashFlowService cashFlow;

	private final AccountValueBackfillService accountValueBackfill;

	private final IngestBackfillService backfills;

	private final IngestStateService ingest;

	/** What a seed run did. */
	public record BackfillResult(int instruments, int daysWritten, int alreadyHeld, int failed,
			String note, List<String> problems) {
	}

	@McpTool(name = "portfolio_backfill_prices",
			description = "Seeds the daily price store from the broker's own chart history, one "
					+ "read per instrument that has NO history yet — so after adding one name to "
					+ "the watchlist this costs one call, not one per tracked instrument. "
					+ "Insert-only: a day the monitor already watched is never overwritten. "
					+ "Seeded days carry a CLOSE ONLY — the chart series has no high or low — so "
					+ "the observed range stays empty for them. Only daily timeframes are "
					+ "accepted. Pass force=true to re-fetch instruments that already hold "
					+ "history, which a wider timeframe needs.")
	public BackfillResult backfillPriceHistory(
			@McpToolParam(description = "Chart timeframe: \"3m\" or \"6m\". Others are refused "
					+ "because they are not one point per trading day.", required = false)
			String timeframe,
			@McpToolParam(description = "Re-fetch instruments that already hold history. Needed "
					+ "only when widening the timeframe; leave unset otherwise.", required = false)
			Boolean force) {

		String wanted = StringUtils.hasText(timeframe) ? timeframe.strip() : "3m";
		if (!PriceBackfillService.isDailyTimeframe(wanted)) {
			// Refused rather than accepted-and-reduced: an intraday or sparse series would leave a
			// grid that does not match what capture writes, and sparse rows read as history held.
			return new BackfillResult(0, 0, 0, 0,
					"Not a daily timeframe: " + wanted + ". Use one of "
							+ PriceBackfillService.dailyTimeframes() + ".", List.of());
		}

		// The names the brief actually draws, so the seed covers exactly what the report reads.
		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();
		List<String> isins = Stream.concat(
						snapshot.holdings().stream().map(Holding::isin),
						snapshot.watchlist().stream().map(WatchItem::isin))
				.distinct()
				.toList();

		PriceBackfillService.Seeded seeded = this.backfill.seed(isins, wanted,
				snapshot.currency(), Boolean.TRUE.equals(force));
		int notAsked = isins.size() - seeded.instruments() - seeded.failed() - seeded.skipped();
		String asked = notAsked > 0
				? "; stopped early with " + notAsked + " instrument(s) not reached, so run it again later"
				: Boolean.TRUE.equals(force) ? "; every instrument was asked for"
				: "; instruments that already hold history were not asked for";
		return new BackfillResult(seeded.instruments(), seeded.daysWritten(), seeded.skipped(),
				seeded.failed(),
				"Seeded from " + wanted + asked + ", and days already held were left alone.",
				seeded.problems());
	}

	/** What one income backfill pass did. */
	public record IncomeBackfillResult(int fetched, int written, int alreadyHeld, List<String> kinds,
			String note) {
	}

	@McpTool(name = "portfolio_backfill_income",
			description = "Fetches the account's income records — distributions, interest and "
					+ "standalone tax bookings — reaching back over the whole history, in ONE "
					+ "filtered broker call. Needed once: the ordinary 10-minute sync already "
					+ "carries income from the day it started, but never asks for anything older. "
					+ "Upserts by the broker's transaction id, so running it twice is harmless "
					+ "and enrichment already attached is kept. Withheld and gross figures are "
					+ "NOT fetched here — they arrive per record from the enrichment that runs "
					+ "with each sync tick.")
	public IncomeBackfillResult backfillIncomeHistory() {
		IncomeBackfillService.Seeded seeded = this.backfills.seedIncome();
		return new IncomeBackfillResult(seeded.fetched(), seeded.written(), seeded.alreadyHeld(),
				seeded.kinds(),
				seeded.written() == 0 && seeded.fetched() > 0
						? "Every record fetched was already held; nothing changed."
						: "Records cached. Gross and withheld figures follow from the enrichment "
								+ "that runs with each sync tick.");
	}

	/** One settlement basis of a period's cash flow. */
	public record CashTotals(String in, String out, String net, int movements) {
	}

	/** One movement, as the answer lists what it summed. */
	public record CashMovement(String date, String kind, String amount, String status,
			String description) {
	}

	/** A period's cash flow, on both bases, with what it covered and when the broker was last read. */
	public record CashFlowResult(String from, String to, String currency, CashTotals settled,
			CashTotals allStatuses, boolean basesAgree, boolean coversWholePeriod,
			String earliestHeld, long foreignCurrency, List<CashMovement> movements, String note,
			String dataAsOf) {
	}

	@McpTool(name = "portfolio_cash_flow",
			description = "Money paid into and taken out of the account over a period — deposits "
					+ "and withdrawals, NOT dividends or interest, which are income. Answers "
					+ "\"how much did I invest this month with new cash\". Two totals always: "
					+ "settled is what the broker has cleared, allStatuses includes a deposit it "
					+ "has confirmed but not yet settled. They are different facts and the answer "
					+ "never picks one. Dates are inclusive, ISO yyyy-MM-dd. Reads the cache the "
					+ "sync fills; run portfolio_backfill_cash once for movements older than it.")
	public CashFlowResult cashFlow(
			@McpToolParam(description = "First day of the period, ISO yyyy-MM-dd, inclusive.")
			String from,
			@McpToolParam(description = "Last day of the period, ISO yyyy-MM-dd, inclusive.")
			String to) {
		LocalDate start = LocalDate.parse(from);
		LocalDate end = LocalDate.parse(to);
		// Refused rather than answered: an inverted range matches nothing, and the answer would be
		// a confident 0.00 with "every movement is settled" against a question nobody asked.
		if (start.isAfter(end)) {
			throw new IllegalArgumentException(
					"from (" + from + ") is after to (" + to + "); the period is inverted.");
		}
		CashFlowService.Period period = this.cashFlow.between(start, end);
		return new CashFlowResult(
				period.from().toString(), period.to().toString(), period.currency(),
				totals(period.settled()), totals(period.allStatuses()),
				period.basesAgree(), period.coversWholePeriod(),
				Objects.isNull(period.earliestHeld()) ? null
						: period.earliestHeld().toLocalDate().toString(),
				period.foreignCurrency(),
				period.movements().stream()
						.map(movement -> new CashMovement(
								movement.at().toLocalDate().toString(), movement.kind().name(),
								movement.amount().toPlainString(), movement.status(),
								movement.description()))
						.toList(),
				note(period), this.ingest.asOf(IngestDataset.TRANSACTIONS));
	}

	private static CashTotals totals(CashFlowService.Totals totals) {
		return new CashTotals(totals.in().toPlainString(), totals.out().toPlainString(),
				totals.net().toPlainString(), totals.movements());
	}

	/** Says what the figures do not cover, rather than leaving a partial total to read as whole. */
	private static String note(CashFlowService.Period period) {
		if (Objects.isNull(period.earliestHeld())) {
			return "No cash movements are cached at all; run portfolio_backfill_cash.";
		}
		String coverage = period.coversWholePeriod() ? ""
				: "The first movement held is from " + period.earliestHeld().toLocalDate()
						+ ", after the start asked for. The totals are complete if "
						+ "portfolio_backfill_cash has run since the account was opened; otherwise run it once. ";
		// An empty period must say so. basesAgree() is vacuously true over no movements, and
		// asserting settlement about movements that do not exist is a confident wrong answer.
		String basis = period.allStatuses().movements() == 0
				? "No stored movement falls in this period."
				: period.basesAgree()
						? "Every stored movement in the period is settled, so both totals agree."
						: "Settled and all-status differ: the period holds money sent but not "
								+ "yet cleared.";
		return period.foreignCurrency() == 0 ? coverage + basis
				: coverage + basis + " " + period.foreignCurrency() + " movement(s) in another currency are "
						+ "left out of both totals — they are never converted.";
	}

	/** What a cash seed run did. */
	public record CashBackfillResult(int fetched, int written, int alreadyHeld, List<String> kinds,
			String note) {
	}

	@McpTool(name = "portfolio_backfill_cash",
			description = "Fetches the account's cash movements — deposits, withdrawals and "
					+ "the fees the broker books on their own — reaching back over the whole "
					+ "history, in ONE filtered broker call. Needed "
					+ "once: the ordinary sync carries movements from the day it started but never "
					+ "asks for anything older. Upserts by the broker's transaction id, so running "
					+ "it twice is harmless.")
	public CashBackfillResult backfillCashHistory() {
		CashFlowBackfillService.Seeded seeded = this.backfills.seedCash();
		return new CashBackfillResult(seeded.fetched(), seeded.written(), seeded.alreadyHeld(),
				seeded.kinds(),
				seeded.written() == 0 && seeded.fetched() > 0
						? "Every movement fetched was already held; nothing changed."
						: "Movements cached.");
	}

	@McpTool(name = "portfolio_backfill_account_value",
			description = "Fills the account's daily total for the days before the monitor began "
					+ "keeping it, for the projection report's lifetime P/L chart. NO broker call. "
					+ "Rebuilds each weekday: holdings from the trade history at stored closing "
					+ "prices, plus cash walked back from the newest broker-stated cash (order fees "
					+ "are not stored, so not in it). A weekday with a holding no stored close "
					+ "covers is skipped, never undercounted. Returns how far the rebuild is from "
					+ "any total already stored for the same day. Idempotent; "
					+ "never touches a day the monitor kept.")
	public AccountValueBackfillService.Result backfillAccountValue() {
		return this.accountValueBackfill.backfill();
	}

	/**
	 * The symbol to look this instrument up under, which is not always the broker's ticker.
	 *
	 * <p>The broker returns no ticker for most of this account — 7 of 8 held rows — so without this a
	 * caller falls back to searching a company name: "Palantir Technologies" instead of PLTR. The
	 * skills already assumed the symbol reached them; it did not.
	 *
	 * <p>Beside {@code ticker}, not replacing it: one is what the broker calls the instrument, the
	 * other what a data provider does, and overwriting the first would change the alert text, which is
	 * frozen character for character.
	 */
	private HoldingVerdict describe(Verdict verdict, AlertState alerts) {
		// The streak this holding's alerts are on, read from the same state the gate writes —
		// with the gate a continuation in the run's direction would face.
		//
		// A verdict without standing has no streak: the gate clears it on this cycle too.
		Run run = verdict.actionable()
				? alerts.run(AlertKey.of(verdict)).orElse(null) : null;
		return HoldingVerdict.of(verdict, researchSymbol(verdict.isin(), verdict.ticker()), run,
				Objects.isNull(run) ? null
						: this.ladder.continuationGate(run, laddersFor(verdict.action())));
	}

	private RealertLadderService.Ladders laddersFor(Action action) {
		LadderProperties pair = action == Action.BUY
				? this.settings.verdict().realert().buy()
				: this.settings.verdict().realert().sell();
		return new RealertLadderService.Ladders(pair.up(), pair.down(),
				this.settings.verdict().realert().runResetRetracePct());
	}

	private String researchSymbol(String isin, String brokerTicker) {
		String symbol = this.instruments.forIsin(isin).symbolOr(brokerTicker);
		return !StringUtils.hasText(symbol) ? null : symbol;
	}

	/**
	 * @param muted suppression is reported alongside the action, so a silenced rule never reads
	 *     as one that did not fire
	 * @param runDirection UP or DOWN while the holding is on a streak of same-direction alerts,
	 *     null otherwise; {@code runLength} counts its consecutive fires and {@code runGate} is
	 *     the gate a continuation the same way would face — the streak's next bar, not a promise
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
			String toward,
			String runDirection,
			Integer runLength,
			BigDecimal runGate) {

		static HoldingVerdict of(Verdict verdict, String researchSymbol, Run run,
				BigDecimal nextGate) {
			return new HoldingVerdict(verdict.isin(), verdict.name(), verdict.ticker(),
					researchSymbol,
					verdict.action().name(), verdict.muted(), verdict.actionable(),
					verdict.quantity(), verdict.price(), verdict.averageCost(), verdict.value(),
					verdict.profitLossAbsolute(), verdict.profitLossPercent(),
					verdict.sellAt(), verdict.buyAt(), verdict.distancePercent(),
					verdict.toward().name(),
					Objects.isNull(run) ? null : run.direction().name(),
					Objects.isNull(run) ? null : run.length(),
					nextGate);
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

		static WatchedInstrument of(WatchItem item,
				String researchSymbol) {
			return new WatchedInstrument(item.isin(), item.name(), item.ticker(), researchSymbol,
					item.price(), item.currency(), item.dayChangePercent(), item.staleQuote());
		}
	}

	/**
	 * @param issues positions the broker could not price, reported rather than silently dropped
	 * @param watchlist instruments watched but not held. Two skills read it from here to research
	 *     its names — without it they cover only holdings and silently drop everything the user
	 *     asked to be told about, which looks exactly like a complete answer.
	 * @param monitoringCurrent whether the monitor has actually been running; a status that omits
	 *     this reads as reassurance when the monitor has been dead for days
	 * @param monitoringSummary the same fact in a sentence, so a caller cannot report the verdicts
	 *     without also being handed how current they are
	 * @param dataAsOf when the holdings and prices were last read from the broker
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
			String monitoringSummary,
			String dataAsOf) {
	}

	@McpTool(name = "portfolio_status",
			description = "Current holdings with a verdict for each — SELL, BUY or HOLD — against "
					+ "the configured thresholds. Read-only. Includes the broker session mode and "
					+ "any position that could not be evaluated.")
	public PortfolioStatus getPortfolioStatus() {
		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();
		MonitoringCoverageService.Coverage cover = this.coverage.at(this.clock.instant());
		// One load for the whole answer: the state document is replaced wholesale by the
		// monitor, so per-holding reads are the same bytes fetched once per row.
		AlertState alerts = this.alertState.load();
		return new PortfolioStatus(
				snapshot.sessionMode().label(),
				snapshot.agentMode(),
				snapshot.currency(),
				snapshot.verdicts().stream().map(verdict -> describe(verdict, alerts)).toList(),
				snapshot.actionable().stream().map(verdict -> describe(verdict, alerts)).toList(),
				snapshot.watchlist().stream()
						.map(item -> WatchedInstrument.of(item,
								researchSymbol(item.isin(), item.ticker())))
						.toList(),
				snapshot.issues(),
				cover.current(),
				cover.summary(),
				this.ingest.asOf(IngestDataset.SNAPSHOT));
	}

	/** @param dataAsOf when the price behind it was last read from the broker */
	public record ExplainedVerdict(HoldingVerdict verdict, String dataAsOf) {
	}

	@McpTool(name = "portfolio_explain_verdict",
			description = "Why one holding is SELL, BUY or HOLD: its cost basis, current price, "
					+ "the thresholds that applied, and how far it is from the line that matters.")
	public ExplainedVerdict explainVerdict(
			@McpToolParam(description = "ISIN, ticker, or whole words of the instrument name",
					required = true) String instrument) {
		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();
		return snapshot.find(instrument, verdict -> researchSymbol(verdict.isin(), verdict.ticker()),
				isin -> researchSymbol(isin, null))
				.map(verdict -> new ExplainedVerdict(describe(verdict, this.alertState.load()),
						this.ingest.asOf(IngestDataset.SNAPSHOT)))
				// Not found is stated, never answered with a guess about a different holding.
				.orElseThrow(() -> new IllegalArgumentException(
						snapshot.whyNoVerdict(instrument, isin -> researchSymbol(isin, null)).map(why -> "No verdict: " + why)
								.orElse("Nothing held matching '" + instrument + "'.")));
	}
}
