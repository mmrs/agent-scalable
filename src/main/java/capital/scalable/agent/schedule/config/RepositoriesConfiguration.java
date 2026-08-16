package capital.scalable.agent.schedule.config;

import java.time.Clock;
import java.time.Duration;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.repository.MongoTradeHistoryRepository;
import capital.scalable.agent.broker.repository.TradeHistoryDocumentRepository;
import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.schedule.repository.AlertStateDocumentRepository;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateDocumentRepository;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateDocumentRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;
import capital.scalable.agent.schedule.repository.MongoAlertStateRepository;
import capital.scalable.agent.schedule.repository.MongoCycleStateRepository;
import capital.scalable.agent.schedule.repository.MongoExtremeStateRepository;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Where the monitor's state is kept: MongoDB, with nothing behind it.
 *
 * <p>Each repository is injected rather than looked up, so a missing collection ends the launch
 * naming the bean.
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

	@Bean
	AlertStateRepository alertStateRepository(AlertStateDocumentRepository documents) {
		log.info("Alert state is persisted to MongoDB.");
		return new MongoAlertStateRepository(documents);
	}

	@Bean
	CycleStateRepository cycleStateRepository(CycleStateDocumentRepository documents) {
		return new MongoCycleStateRepository(documents);
	}

	/** Where completed trading days are kept. */
	@Bean
	TradeHistoryRepository tradeHistoryRepository(TradeHistoryDocumentRepository documents) {
		log.info("Trade history is cached in MongoDB.");
		return new MongoTradeHistoryRepository(documents);
	}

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
			@Value("${agent.broker.history-refetch-days}") int refetchDays) {
		return () -> {
			// Zero is off outright, not "expire immediately" — a cache that rebuilt on every read
			// would cost the full paging it exists to avoid, plus the writes.
			if (maxAge.isZero() || maxAge.isNegative()) {
				log.info("Trade history caching is off; the full history is paged per report.");
				return;
			}
			log.info("Trade history is cached; today and the {} day(s) before it stay live.", refetchDays);
			normaliser.cacheHistoryWith(history, maxAge, refetchDays, clock);
		};
	}

	@Bean
	ExtremeStateRepository extremeStateRepository(ExtremeStateDocumentRepository documents) {
		return new MongoExtremeStateRepository(documents);
	}
}
