package capital.scalable.agent.schedule.config;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Set;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.chat.service.AlertTextService;
import capital.scalable.agent.chat.service.ChatAuthorisationService;
import capital.scalable.agent.chat.service.ChatBridgeStatusService;
import capital.scalable.agent.chat.service.PollerSupervisorService;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.AlertsProperties;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.config.service.InstrumentTableService;
import capital.scalable.agent.engine.service.ExtremeTrackerService;
import capital.scalable.agent.engine.service.RealertGateService;
import capital.scalable.agent.engine.service.RealizedLedger;
import capital.scalable.agent.engine.service.StatePrunerService;
import capital.scalable.agent.engine.service.VerdictEngine;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.market.client.LogoCache;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.platform.DesktopNotifier;
import capital.scalable.agent.platform.Platform;
import capital.scalable.agent.portfolio.PortfolioService;
import capital.scalable.agent.reports.service.AlertArchiveService;
import capital.scalable.agent.reports.service.ReportArchiveService;
import capital.scalable.agent.reports.service.ReportRendererService;
import capital.scalable.agent.schedule.service.AlertJournalService;
import capital.scalable.agent.schedule.service.BackgroundStatusService;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;
import capital.scalable.agent.schedule.service.EarningsDigestService;
import capital.scalable.agent.schedule.service.EarningsScheduleService;
import capital.scalable.agent.schedule.service.MarketHoursService;
import capital.scalable.agent.schedule.service.MonitorCycleService;
import capital.scalable.agent.schedule.service.MonitorScheduleService;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;
import capital.scalable.agent.usage.UsageRecorder;
import capital.scalable.agent.usage.repository.MongoUsageEventRepository;
import capital.scalable.agent.usage.repository.UsageEventDocumentRepository;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Wires the monitor's schedule.
 *
 * <p>Repositories fall back to in-memory when no store is configured, so the application starts
 * and the MCP surface works without a database. That is deliberate: a missing database should
 * cost persistence, not the ability to answer a question about a portfolio.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class ScheduleConfiguration {

	@Bean
	Clock clock() {
		return Clock.systemDefaultZone();
	}

	@Bean
	Platform platform() {
		return Platform.current();
	}

	@Bean
	TelegramClient telegramClient(ChatProperties chat,
			UsageRecorder usage) {
		// One client for both directions. Outbound alerts and inbound questions share a token, so
		// binding them to different property names would let the two halves disagree about which
		// bot they are.
		TelegramClient client = new TelegramClient(chat.token(), chat.pollTimeout(),
				chat.replyTimeout(), chat.sendRetries(), chat.sendRetryBackoff());
		client.recordUsageWith(method -> usage.record(UsageRecorder.Kind.HTTP, method, "telegram"));
		return client;
	}

	@Bean
	AlertDeliveryService alertDelivery(TelegramClient telegram,
			ChatProperties chat,
			AlertsProperties alerts, DesktopNotifier desktop,
			@Value("${agent.currency:EUR}") String currency, ScClient client) {
		// The client knows whether this run reads fixtures; delivery inherits that so fixture
		// data can never reach a real chat, however the rest of the wiring is configured.
		return new AlertDeliveryService(telegram, new ChatAuthorisationService(chat.id()), new AlertTextService(),
				chat.id(), currency, desktop, client.isOffline(),
				new AlertDeliveryService.Routing(Set.copyOf(alerts.desktopKinds()),
						Set.copyOf(alerts.telegramKinds())));
	}

	/**
	 * The scheduled monitor is opt-out rather than always-on, because a running schedule reaches
	 * a real brokerage account. Anything that boots this application without meaning to monitor —
	 * a test, a one-shot render — sets this false.
	 *
	 * <p>Note that this also withdraws {@code run_monitor_cycle}, which is built from this
	 * bean: with the schedule off there is no manual trigger either. Every other capability is
	 * unaffected.
	 */
	@Bean
	@ConditionalOnProperty(name = "agent.monitor.enabled", havingValue = "true",
			matchIfMissing = true)
	MonitorScheduleService monitorSchedule(MonitorCycleService cycle, PortfolioService portfolio,
			AlertDeliveryService delivery, Clock clock,
			ReportArchiveService reports, AgentProperties properties) {
		MonitorScheduleService schedule = new MonitorScheduleService(cycle, portfolio, delivery, clock,
				new RateLimitBreakerService(properties.monitor().rateLimitCoolOff(), clock));
		// The journal goes beside the reports, so a fixture run redirects both together rather
		// than leaving fixture-derived alerts in the live tree.
		schedule.setJournal(new AlertArchiveService(reports.root()));
		return schedule;
	}

	/**
	 * Durable when a database is present, in memory otherwise — decided at creation time, for the
	 * same reason the repositories are (see {@code RepositoriesConfiguration}).
	 */
	@Bean
	UsageRecorder usageRecorder(Clock clock,
			ObjectProvider<UsageEventDocumentRepository> documents) {
		UsageEventDocumentRepository stored = documents.getIfAvailable();
		if (Objects.isNull(stored)) {
			return UsageRecorder.inMemory(clock);
		}
		// One place knows how to wire both directions.
		return MongoUsageEventRepository.recorderFor(stored, clock);
	}

	/**
	 * Written, wired to nothing, and shipped that way: every report rendered without logos while
	 * a complete implementation sat unused. Null when disabled — ReportTools renders logo-less.
	 */
	@Bean
	@ConditionalOnProperty(name = "agent.report.logos-enabled", havingValue = "true",
			matchIfMissing = true)
	LogoCache logoCache(
			@Value("${agent.report.logo-cache-dir:data/logos}") Path directory,
			@Value("${agent.report.logo-url-template:https://assets.parqet.com/logos/isin/{isin}}")
			String urlTemplate,
			@Value("${agent.report.logo-max-bytes:262144}") long maxBytes,
			@Value("${agent.report.logo-timeout:6s}") Duration timeout) {
		return new LogoCache(directory, urlTemplate, maxBytes, timeout);
	}

	@Bean
	ReportTools reportTools(PortfolioService portfolio, ReportRendererService renderer,
			ReportArchiveService archive, Clock clock, ScClient client, TradeNormaliserService trades,
			RealizedLedger ledger, ObjectProvider<LogoCache> logos,
			ObjectProvider<AlertDeliveryService> delivery) {
		return new ReportTools(portfolio, renderer, archive, clock, client, trades, ledger,
				logos.getIfAvailable(), delivery.getIfAvailable());
	}

	@Bean
	FinanceClient financeClient(@Value("${agent.market.api-key:}") String apiKey,
			@Value("${agent.market.timeout:10s}") Duration timeout,
			@Value("${agent.market.min-request-interval:1100ms}") Duration minInterval,
			UsageRecorder usage) {
		FinanceClient client = new FinanceClient(apiKey, timeout, minInterval);
		client.recordUsageWith(name -> usage.record(UsageRecorder.Kind.HTTP, name, "market"));
		return client;
	}

	/**
	 * Lets discovery fill the market-data symbol of a newly seen instrument by ISIN lookup.
	 *
	 * <p>Wired only when a key exists: without one every lookup would fail, and each discovery
	 * would log a warning for a state that is simply "market data is off".
	 *
	 * <p>The backfill covers names discovered before the resolver existed, and runs on its own
	 * thread because its lookups are paced — boot must not wait out one pause per unmapped row.
	 */
	@Bean
	InitializingBean discoverySymbolResolution(InstrumentTableService table,
			FinanceClient finance) {
		return () -> {
			if (!finance.isAvailable()) {
				return;
			}
			table.resolveSymbolsWith(finance::symbolForIsin);
			Thread backfill = new Thread(table::backfillSymbols, "symbol-backfill");
			backfill.setDaemon(true);
			backfill.start();
		};
	}

	/**
	 * Opt-out for the same reason the monitor is: a running schedule reaches a real account and
	 * writes to a real chat. Anything that boots this application without meaning to push — a test,
	 * a one-shot render — sets this false.
	 */
	@Bean
	@ConditionalOnProperty(name = "agent.earnings.enabled", havingValue = "true",
			matchIfMissing = true)
	EarningsScheduleService earningsSchedule(EarningsDigestService digest, AlertDeliveryService delivery,
			EarningsProperties earnings, Clock clock,
			AgentProperties properties) {
		// The exchange's zone, not the machine's: the configured times are Berlin local, and a
		// travelling laptop must not move when the digest fires.
		return new EarningsScheduleService(digest, delivery, earnings, clock,
				ZoneId.of(properties.marketHours().zone()));
	}

	@Bean
	BackgroundStatusService backgroundStatusService(
			ObjectProvider<PollerSupervisorService> supervisor,
			ObjectProvider<ChatBridgeStatusService> chatPoller,
			TelegramClient telegram, FinanceClient finance,
			ObjectProvider<EarningsScheduleService> earningsSchedule,
			ReportArchiveService reports,
			@Value("${agent.monitor.enabled:true}") boolean monitorEnabled) {
		return new BackgroundStatusService(supervisor, chatPoller, telegram, finance,
				earningsSchedule, reports.root(), monitorEnabled);
	}

}
