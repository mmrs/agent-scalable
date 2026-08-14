package capital.scalable.agent.schedule.config;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.repository.InMemoryTradeHistoryRepository;
import capital.scalable.agent.broker.repository.MongoTradeHistoryRepository;
import capital.scalable.agent.broker.repository.TradeHistoryDocumentRepository;
import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.config.FixtureRun;
import capital.scalable.agent.schedule.repository.AlertStateDocumentRepository;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateDocumentRepository;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateDocumentRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;
import capital.scalable.agent.schedule.repository.InMemoryAlertStateRepository;
import capital.scalable.agent.schedule.repository.InMemoryCycleStateRepository;
import capital.scalable.agent.schedule.repository.InMemoryExtremeStateRepository;
import capital.scalable.agent.schedule.repository.MongoAlertStateRepository;
import capital.scalable.agent.schedule.repository.MongoCycleStateRepository;
import capital.scalable.agent.schedule.repository.MongoExtremeStateRepository;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Chooses where the monitor's state is kept, and says which it chose.
 *
 * <p>Decided at creation through an {@link ObjectProvider}, not by {@code @ConditionalOnBean}: that
 * is evaluated before auto-configuration defines {@code MongoOperations}, so it never matched and the
 * in-memory fallback won even with a reachable database — every restart re-announcing every position.
 *
 * <p>A fixture run never persists, whatever the database says: fixture state is indistinguishable
 * from real once written, and stamping the cycle clock would erase the evidence of a real outage.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class RepositoriesConfiguration {

	@Bean
	AlertStateRepository alertStateRepository(ObjectProvider<AlertStateDocumentRepository> documents,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (FixtureRun.isFixtureRun(fixtures)) {
			log.info("Fixture run — alert state is in memory and will not reach the database.");
			return new InMemoryAlertStateRepository();
		}
		AlertStateDocumentRepository stored = documents.getIfAvailable();
		if (Objects.isNull(stored)) {
			// Said out loud: running without persistence is a legitimate mode, but discovering it
			// by noticing repeated alerts is not.
			log.warn("No database configured — alert state is in memory and will not survive a "
					+ "restart. A restart will re-seed rather than re-announce, but nothing is kept.");
			return new InMemoryAlertStateRepository();
		}
		log.info("Alert state is persisted to MongoDB.");
		return new MongoAlertStateRepository(stored);
	}

	@Bean
	CycleStateRepository cycleStateRepository(ObjectProvider<CycleStateDocumentRepository> documents,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (FixtureRun.isFixtureRun(fixtures)) {
			// The important half. A fixture cycle that stamped the live clock would report the
			// monitoring as current and hide a genuine outage.
			log.info("Fixture run — the cycle clock is in memory and the live one is left alone.");
			return new InMemoryCycleStateRepository();
		}
		CycleStateDocumentRepository stored = documents.getIfAvailable();
		return stored == null ? new InMemoryCycleStateRepository()
				: new MongoCycleStateRepository(stored);
	}

	/**
	 * Where completed trading days are kept.
	 *
	 * <p>Fixture runs get the in-memory one for the reason the others do — a fixture is one recorded
	 * envelope per command, and a ledger built from fixture trades must never outlive the run.
	 */
	@Bean
	TradeHistoryRepository tradeHistoryRepository(
			ObjectProvider<TradeHistoryDocumentRepository> documents,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (FixtureRun.isFixtureRun(fixtures)) {
			return new InMemoryTradeHistoryRepository();
		}
		TradeHistoryDocumentRepository stored = documents.getIfAvailable();
		if (Objects.isNull(stored)) {
			// Worth saying: without it every P&L report pages the whole history again, which is
			// the cost this cache exists to remove.
			log.warn("No database configured — trade history is cached in memory only, so every "
					+ "restart re-pages the full history.");
			return new InMemoryTradeHistoryRepository();
		}
		log.info("Trade history is cached in MongoDB.");
		return new MongoTradeHistoryRepository(stored);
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
	ExtremeStateRepository extremeStateRepository(
			ObjectProvider<ExtremeStateDocumentRepository> documents,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (FixtureRun.isFixtureRun(fixtures)) {
			// Fixture prices setting durable records would decorate live alerts with highs no
			// real market ever printed.
			return new InMemoryExtremeStateRepository();
		}
		ExtremeStateDocumentRepository stored = documents.getIfAvailable();
		return stored == null ? new InMemoryExtremeStateRepository()
				: new MongoExtremeStateRepository(stored);
	}
}
