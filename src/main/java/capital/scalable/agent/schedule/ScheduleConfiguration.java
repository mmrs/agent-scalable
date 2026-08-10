package capital.scalable.agent.schedule;

import java.time.Clock;

import capital.scalable.agent.chat.AlertDelivery;
import capital.scalable.agent.chat.AlertText;
import capital.scalable.agent.chat.ChatAuthorisation;
import capital.scalable.agent.chat.TelegramClient;
import capital.scalable.agent.broker.ScClient;
import capital.scalable.agent.broker.TradeNormaliser;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.engine.RealizedLedger;
import capital.scalable.agent.engine.RealertGate;
import capital.scalable.agent.engine.ExtremeTracker;
import capital.scalable.agent.engine.StatePruner;
import capital.scalable.agent.engine.WatchBand;
import capital.scalable.agent.engine.VerdictEngine;
import capital.scalable.agent.platform.DesktopNotifier;
import capital.scalable.agent.market.FinanceClient;
import capital.scalable.agent.chat.PollerSupervisor;
import capital.scalable.agent.mcp.BotTools;
import capital.scalable.agent.mcp.EarningsTools;
import capital.scalable.agent.mcp.MonitorTools;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.mcp.UsageTools;
import capital.scalable.agent.platform.Platform;
import capital.scalable.agent.reports.ReportArchive;
import capital.scalable.agent.reports.ReportRenderer;
import capital.scalable.agent.usage.UsageRecorder;
import capital.scalable.agent.portfolio.PortfolioService;
import capital.scalable.agent.store.AlertJournal;
import capital.scalable.agent.store.AlertStateRepository;
import capital.scalable.agent.store.CycleStateRepository;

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
	MarketHours marketHours(AgentProperties properties) {
		return new MarketHours(properties);
	}

	/**
	 * Answers "is monitoring current?" without running a cycle — the one question a dead monitor
	 * cannot answer for itself.
	 */
	@Bean
	MonitoringCoverage monitoringCoverage(CycleStateRepository cycles, MarketHours marketHours) {
		return new MonitoringCoverage(cycles, marketHours);
	}

	@Bean
	AlertJournal alertJournal(AlertStateRepository repository) {
		return new AlertJournal(repository);
	}

	@Bean
	Platform platform() {
		return Platform.current();
	}

	@Bean
	DesktopNotifier desktopNotifier(Platform platform,
			@Value("${agent.notifications.timeout}") java.time.Duration timeout,
			@Value("${agent.notifications.enabled}") boolean enabled,
			@Value("${agent.notifications.prefer-terminal-notifier}") boolean preferTerminalNotifier,
			@Value("${agent.notifications.sender}") String sender,
			@Value("${agent.notifications.sound}") String sound) {
		return new DesktopNotifier(platform, timeout, enabled, preferTerminalNotifier, sender,
				sound);
	}

	@Bean
	TelegramClient telegramClient(capital.scalable.agent.config.ChatProperties chat,
			UsageRecorder usage) {
		// One client for both directions. Outbound alerts and inbound questions share a token, so
		// binding them to different property names would let the two halves disagree about which
		// bot they are.
		TelegramClient client = new TelegramClient(chat.token(), chat.pollTimeout(),
				chat.replyTimeout());
		client.recordUsageWith(method -> usage.record(UsageRecorder.Kind.HTTP, method, "telegram"));
		return client;
	}

	@Bean
	AlertDelivery alertDelivery(TelegramClient telegram,
			capital.scalable.agent.config.ChatProperties chat, DesktopNotifier desktop,
			@Value("${agent.currency:EUR}") String currency, ScClient client) {
		// The client knows whether this run reads fixtures; delivery inherits that so fixture
		// data can never reach a real chat, however the rest of the wiring is configured.
		return new AlertDelivery(telegram, new ChatAuthorisation(chat.id()), new AlertText(),
				chat.id(), currency, desktop, client.isOffline());
	}

	@Bean
	MonitorCycle monitorCycle(MarketHours marketHours, VerdictEngine engine, RealertGate gate,
			WatchBand watchBand, StatePruner pruner, ExtremeTracker extremes,
			AlertJournal journal, CycleStateRepository cycles,
			capital.scalable.agent.store.ExtremeStateRepository extremeState,
			AgentProperties properties) {
		return new MonitorCycle(marketHours, engine, gate, watchBand, pruner, extremes, journal,
				cycles, extremeState, properties);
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
	MonitorSchedule monitorSchedule(MonitorCycle cycle, PortfolioService portfolio,
			AlertDelivery delivery, Clock clock,
			capital.scalable.agent.reports.ReportArchive reports) {
		MonitorSchedule schedule = new MonitorSchedule(cycle, portfolio, delivery, clock);
		// The journal goes beside the reports, so a fixture run redirects both together rather
		// than leaving fixture-derived alerts in the live tree.
		schedule.setJournal(new capital.scalable.agent.reports.AlertArchive(reports.root()));
		return schedule;
	}

	/**
	 * Durable when a database is present, in memory otherwise — decided at creation time, for the
	 * same reason the repositories are (see {@code StoreConfiguration}).
	 */
	@Bean
	UsageRecorder usageRecorder(Clock clock,
			org.springframework.beans.factory.ObjectProvider<
					org.springframework.data.mongodb.core.MongoOperations> mongo) {
		var operations = mongo.getIfAvailable();
		if (operations == null) {
			return UsageRecorder.inMemory(clock);
		}
		// One place knows how to wire both directions.
		return capital.scalable.agent.store.MongoUsageLog.recorderFor(operations, clock);
	}

	@Bean
	UsageTools usageTools(UsageRecorder recorder, Clock clock) {
		return new UsageTools(recorder, clock);
	}

	/**
	 * The research instruction for the market brief.
	 *
	 * <p>A bean because the prompt provider scans them; the class holds no state and takes no
	 * collaborators, since everything it needs to say is about work the host does before calling.
	 */
	@Bean
	capital.scalable.agent.mcp.AdvisoryPrompts advisoryPrompts() {
		return new capital.scalable.agent.mcp.AdvisoryPrompts();
	}

	/**
	 * Written, wired to nothing, and shipped that way: every report rendered without logos while
	 * a complete implementation sat unused. Null when disabled — ReportTools renders logo-less.
	 */
	@Bean
	@ConditionalOnProperty(name = "agent.report.logos-enabled", havingValue = "true",
			matchIfMissing = true)
	capital.scalable.agent.market.LogoCache logoCache(
			@Value("${agent.report.logo-cache-dir:data/logos}") java.nio.file.Path directory,
			@Value("${agent.report.logo-url-template:https://assets.parqet.com/logos/isin/{isin}}")
			String urlTemplate,
			@Value("${agent.report.logo-max-bytes:262144}") long maxBytes,
			@Value("${agent.report.logo-timeout:6s}") java.time.Duration timeout) {
		return new capital.scalable.agent.market.LogoCache(directory, urlTemplate, maxBytes,
				timeout);
	}

	@Bean
	ReportTools reportTools(PortfolioService portfolio, ReportRenderer renderer,
			ReportArchive archive, Clock clock, ScClient client, TradeNormaliser trades,
			RealizedLedger ledger,
			org.springframework.beans.factory.ObjectProvider<
					capital.scalable.agent.market.LogoCache> logos) {
		return new ReportTools(portfolio, renderer, archive, clock, client, trades, ledger,
				logos.getIfAvailable());
	}

	@Bean
	TradeNormaliser tradeNormaliser() {
		return new TradeNormaliser();
	}

	@Bean
	@ConditionalOnProperty(name = "agent.monitor.enabled", havingValue = "true",
			matchIfMissing = true)
	MonitorTools monitorTools(MonitorSchedule schedule, PortfolioService portfolio,
			AlertDelivery delivery) {
		return new MonitorTools(schedule, portfolio, delivery);
	}

	@Bean
	FinanceClient financeClient(@Value("${agent.market.api-key:}") String apiKey,
			@Value("${agent.market.timeout:10s}") java.time.Duration timeout,
			@Value("${agent.market.min-request-interval:1100ms}") java.time.Duration minInterval,
			UsageRecorder usage) {
		FinanceClient client = new FinanceClient(apiKey, timeout, minInterval);
		client.recordUsageWith(name -> usage.record(UsageRecorder.Kind.HTTP, name, "market"));
		return client;
	}

	@Bean
	EarningsTools earningsTools(PortfolioService portfolio, FinanceClient finance, Clock clock,
			AgentProperties properties, EarningsDigest digest, AlertDelivery delivery) {
		return new EarningsTools(portfolio, finance, clock, properties, digest, delivery);
	}

	@Bean
	EarningsDigest earningsDigest(PortfolioService portfolio, FinanceClient finance,
			AgentProperties properties,
			capital.scalable.agent.config.EarningsProperties earnings) {
		return new EarningsDigest(portfolio, finance, properties, earnings);
	}

	/**
	 * Opt-out for the same reason the monitor is: a running schedule reaches a real account and
	 * writes to a real chat. Anything that boots this application without meaning to push — a test,
	 * a one-shot render — sets this false.
	 */
	@Bean
	@ConditionalOnProperty(name = "agent.earnings.enabled", havingValue = "true",
			matchIfMissing = true)
	EarningsSchedule earningsSchedule(EarningsDigest digest, AlertDelivery delivery,
			capital.scalable.agent.config.EarningsProperties earnings, Clock clock,
			AgentProperties properties) {
		// The exchange's zone, not the machine's: the configured times are Berlin local, and a
		// travelling laptop must not move when the digest fires.
		return new EarningsSchedule(digest, delivery, earnings, clock,
				java.time.ZoneId.of(properties.marketHours().zone()));
	}

	@Bean
	BotTools botTools(org.springframework.beans.factory.ObjectProvider<PollerSupervisor> poller,
			TelegramClient telegram, FinanceClient finance,
			@Value("${agent.monitor.enabled:true}") boolean monitorEnabled) {
		return new BotTools(poller, telegram, finance, monitorEnabled);
	}
}
