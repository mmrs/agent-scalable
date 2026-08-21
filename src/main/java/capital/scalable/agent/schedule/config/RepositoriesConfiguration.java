package capital.scalable.agent.schedule.config;

import java.time.Clock;
import java.time.Duration;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.broker.service.TradeNormaliserService;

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

}
