package capital.scalable.agent.cash.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.income.model.ObservedIncome;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.portfolio.service.AccountValueHistoryService;
import capital.scalable.agent.portfolio.service.PortfolioService;

import org.springframework.stereotype.Service;

/**
 * Gathers what the calculator needs: the cash, trade and income stores, and the broker's totals.
 *
 * <p>No transaction call: movements, trades and income come from what the sync fills, and the
 * totals from the monitor's last read while it is fresh, else three reads of their own.
 *
 * <p>Realized P/L is computed exactly as {@code report_pnl} computes it — the same ledger over the
 * same cached trades — so the breakdown and the P&amp;L report cannot disagree.
 */
@Service
public class ProjectionService {

	private final CashFlowService cashFlow;

	private final TradeNormaliserService trades;

	private final RealizedLedgerService ledger;

	private final IncomeHistoryRepository income;

	private final PortfolioService portfolio;

	private final ProjectionCalculatorService calculator;

	private final ScClient client;

	private final AccountValueHistoryService accountValue;

	public ProjectionService(CashFlowService cashFlow, TradeNormaliserService trades,
			RealizedLedgerService ledger, IncomeHistoryRepository income,
			PortfolioService portfolio, ProjectionCalculatorService calculator, ScClient client,
			AccountValueHistoryService accountValue) {
		this.cashFlow = cashFlow;
		this.trades = trades;
		this.ledger = ledger;
		this.income = income;
		this.portfolio = portfolio;
		this.calculator = calculator;
		this.client = client;
		this.accountValue = accountValue;
	}

	/**
	 * @param history the account's value per kept day, oldest first; read here, never written
	 * @param check the reconstruction against the reports' own figures, or null with no overlap
	 */
	public record Generated(ProjectionCalculatorService.Projection projection,
			PortfolioService.Stamp stamp, List<AccountValueHistoryService.Point> history,
			AccountValueHistoryService.Comparison check) {
	}

	/** @param monthlyContribution added at each month's end; null assumes none */
	public Generated generate(LocalDate today, BigDecimal monthlyContribution) {
		PortfolioService.AccountTotals totals = this.portfolio.totals();
		String currency = totals.stamp().currency();
		// From the epoch rather than a configured start: the whole history is the question.
		CashFlowService.Period history = this.cashFlow.between(LocalDate.EPOCH, today);

		TradeNormaliserService.CachedLedger cached = this.trades.cachedForLedger(this.client);
		RealizedLedgerService.Report realized = this.ledger.compute(cached.trades(), currency,
				cached.taxes());
		LocalDate earliestTrade = cached.trades().stream()
				.map(Trade::when)
				.filter(Objects::nonNull)
				.min(LocalDate::compareTo)
				.orElse(null);

		List<ObservedIncome> received = this.income.all().stream()
				.map(IncomeHistoryRepository.StoredIncome::observed)
				.filter(one -> inCurrency(one, currency))
				.toList();
		ProjectionCalculatorService.Components components =
				new ProjectionCalculatorService.Components(realized.total(),
						realized.unmatched().size(), totals.unrealized(), totals.unpriced(),
						sum(received, false), sum(received, true));

		ProjectionCalculatorService.Projection projection = this.calculator.project(today,
				history.currency(), history.movements(), history.foreignCurrency(), earliestTrade,
				totals.total(), totals.cash(), monthlyContribution, components);
		return new Generated(projection, totals.stamp(),
				this.accountValue.series(currency, today), this.accountValue.compare(currency));
	}

	/** Settled amounts as the broker signs them: tax charged arrives negative and stays so. */
	private static BigDecimal sum(List<ObservedIncome> received, boolean taxMovements) {
		return received.stream()
				.filter(one -> one.kind().isTaxMovement() == taxMovements)
				.map(ObservedIncome::amount)
				.filter(Objects::nonNull)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/** Never converted: a figure in another currency is left out, as every other total does. */
	private static boolean inCurrency(ObservedIncome one, String currency) {
		return Objects.isNull(one.currency()) || Objects.isNull(currency)
				|| one.currency().equalsIgnoreCase(currency);
	}
}
