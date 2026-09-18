package capital.scalable.agent.schedule.config;

import java.time.Clock;
import java.time.Duration;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.cash.repository.CashFlowHistoryRepository;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Where the monitor's state is kept: MongoDB, with nothing behind it. The adapters declare
 * themselves ({@code @Repository}); what stays here is only the assembly the container cannot
 * express.
 *
 * <p>There were in-memory fallbacks here. They turned an unreachable database into a running agent
 * that re-announced every position after each restart, discovered by noticing the repeated alerts.
 *
 * <p>Fixture state stays out of live state by going to a database of its own — see
 * {@code FixtureDatabaseEnvironmentPostProcessor}. A fixture cycle stamping the live clock would
 * report the monitoring as current and hide a real outage.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class RepositoriesConfiguration {

	/**
	 * Switches the trade cache on, once both halves exist.
	 *
	 * <p>Wired here rather than injected into the normaliser, so that class keeps a no-argument
	 * constructor and its normalising tests stay free of a repository they do not exercise.
	 */
	@Bean
	InitializingBean enableTradeHistoryCache(TradeNormaliserService normaliser,
			TradeHistoryRepository history, Clock clock,
			@Value("${agent.broker.history-cache}") Duration maxAge,
			@Value("${agent.broker.history-refetch-window}") Duration refetchWindow,
			@Value("${agent.broker.reconcile-every}") Duration reconcileEvery) {
		return () -> {
			// Zero is off outright, not "expire immediately" — a cache that rebuilt on every read
			// would cost the full paging it exists to avoid, plus the writes.
			if (maxAge.isZero() || maxAge.isNegative()) {
				log.info("Trade history caching is off; the sync ticks as a no-op and the full "
						+ "history is paged per report instead.");
				return;
			}
			log.info("Trade history is cached; the last {} stay live on every sync.", refetchWindow);
			normaliser.cacheHistoryWith(history, maxAge, refetchWindow, reconcileEvery, clock);
		};
	}

	/**
	 * Switches the income sink on, once both halves exist.
	 *
	 * <p>Separate from the bean above so income can be off while trades are cached, and wired the
	 * same way so the normaliser keeps a no-argument constructor.
	 *
	 * <p>No window of its own on purpose: income is written off the pages the trade cache is
	 * written from, so it inherits that cutoff. Giving it one here would be the first step towards
	 * a second sync.
	 */
	@Bean
	InitializingBean enableIncomeCache(TradeNormaliserService normaliser,
			IncomeHistoryRepository income,
			@Value("${agent.broker.history-cache}") Duration maxAge) {
		return () -> {
			// Gated on the same setting as the trade cache, because it is the same fetch: with
			// caching off, fetch() returns before either sink is written, and wiring this anyway
			// would announce a capability that is off — the failure the line below exists to avoid.
			if (maxAge.isZero() || maxAge.isNegative()) {
				log.info("Income caching is off with the trade cache; the sync writes neither.");
				return;
			}
			log.info("Income is cached from the transactions the sync already reads; "
					+ "no extra broker call.");
			normaliser.cacheIncomeWith(income);
		};
	}

	/**
	 * Switches the cash sink on, on the same terms as income.
	 *
	 * <p>Same fetch, same pages, same gate: cash rides the transactions the trade sync already
	 * reads, so it costs no extra broker call and cannot be on while that sync is off.
	 */
	@Bean
	InitializingBean enableCashFlowCache(TradeNormaliserService normaliser,
			CashFlowHistoryRepository cash,
			@Value("${agent.broker.history-cache}") Duration maxAge) {
		return () -> {
			if (maxAge.isZero() || maxAge.isNegative()) {
				log.info("Cash-flow caching is off with the trade cache; the sync writes neither.");
				return;
			}
			log.info("Cash movements are cached from the transactions the sync already reads; "
					+ "no extra broker call.");
			normaliser.cacheCashFlowsWith(cash);
		};
	}

	/**
	 * Tells the ledger which currency it may total in.
	 *
	 * <p>Separate bean, and unconditional: this is a refusal to sum across currencies, so it must
	 * not ride a switch that turns caching off. Every record on this account is EUR, and the guard
	 * is what keeps that a fact rather than an assumption.
	 */
	@Bean
	InitializingBean nameTheAccountCurrency(TradeNormaliserService normaliser,
			@Value("${agent.currency}") String currency) {
		return () -> normaliser.reportInCurrency(currency);
	}

}
