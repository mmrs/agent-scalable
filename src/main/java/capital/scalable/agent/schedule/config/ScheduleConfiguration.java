package capital.scalable.agent.schedule.config;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.Set;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.cash.service.ProjectionService;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.broker.repository.SessionSightingRepository;
import capital.scalable.agent.broker.service.SessionFileModeService;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.jobs.service.JobMonitorService;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.service.EarningsCalendarSweepService;
import capital.scalable.agent.chat.service.AlertTextService;
import capital.scalable.agent.chat.service.ChatAuthorisationService;
import capital.scalable.agent.chat.service.ChatBridgeStatusService;
import capital.scalable.agent.chat.service.PollerSupervisorService;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.CronCadence;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.config.SessionExpiryProperties;
import capital.scalable.agent.config.AlertsProperties;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.EarningsReactionProperties;
import capital.scalable.agent.config.PnlNoticeProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.config.service.InstrumentTableService;
import capital.scalable.agent.engine.service.ExtremeTrackerService;
import capital.scalable.agent.engine.service.RealertGateService;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.engine.service.StatePrunerService;
import capital.scalable.agent.engine.service.VerdictEngineService;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.market.client.LogoCache;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.platform.Platform;
import capital.scalable.agent.platform.service.DesktopNotifierService;
import capital.scalable.agent.push.service.BrowserPushService;
import capital.scalable.agent.platform.service.PowerSourceService;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.portfolio.service.AccountValueCaptureService;
import capital.scalable.agent.portfolio.service.PositionCaptureService;
import capital.scalable.agent.portfolio.service.PriceCaptureService;
import capital.scalable.agent.portfolio.service.PriceWindowService;
import capital.scalable.agent.reports.repository.AlertJournalDocumentRepository;
import capital.scalable.agent.reports.repository.AlertJournalRepository;
import capital.scalable.agent.reports.repository.MongoAlertJournalRepository;
import capital.scalable.agent.reports.service.AlertArchiveService;
import capital.scalable.agent.reports.service.AlertJournalReportService;
import capital.scalable.agent.reports.service.CashFlowReportService;
import capital.scalable.agent.reports.service.EarningsReactionReportService;
import capital.scalable.agent.reports.service.EarningsReactionService;
import capital.scalable.agent.reports.service.ReportArchiveService;
import capital.scalable.agent.reports.service.ReportRendererService;
import capital.scalable.agent.schedule.repository.AlertStateRepository;
import capital.scalable.agent.schedule.repository.CycleStateRepository;
import capital.scalable.agent.schedule.repository.ExtremeStateRepository;
import capital.scalable.agent.schedule.service.SessionExpiryScheduleService;
import capital.scalable.agent.schedule.service.SessionExpiryService;
import capital.scalable.agent.schedule.service.AlertJournalService;
import capital.scalable.agent.schedule.service.BackgroundStatusService;
import capital.scalable.agent.schedule.service.EarningsCalendarScheduleService;
import capital.scalable.agent.schedule.service.EarningsDigestService;
import capital.scalable.agent.schedule.service.DailyPnlNoticeService;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.chat.service.ChatAuditService;
import capital.scalable.agent.chat.service.ChatProviderRegistryService;
import capital.scalable.agent.config.ScheduledReportsProperties;
import capital.scalable.agent.schedule.service.ReportScheduleService;
import capital.scalable.agent.schedule.service.EarningsScheduleService;
import capital.scalable.agent.schedule.service.MarketHoursService;
import capital.scalable.agent.schedule.service.MonitorCycleService;
import capital.scalable.agent.schedule.service.MonitorScheduleService;
import capital.scalable.agent.schedule.service.PowerScheduleService;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;
import capital.scalable.agent.reminders.repository.ReminderRepository;
import capital.scalable.agent.schedule.service.ReminderScheduleService;
import capital.scalable.agent.schedule.service.TradeHistorySyncScheduleService;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.repository.MongoUsageEventRepository;
import capital.scalable.agent.usage.repository.UsageEventDocumentRepository;
import capital.scalable.agent.usage.service.UsageRecorderService;

import lombok.extern.slf4j.Slf4j;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.mongo.MongoLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import java.util.function.Consumer;

/**
 * Wires the monitor's schedule.
 *
 * <p>Every store here requires the database. A missing collection ends the launch naming the
 * bean rather than starting an agent that monitors a real account and remembers nothing.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableSchedulerLock(defaultLockAtMostFor = "${agent.schedule.lock-at-most-for}")
public class ScheduleConfiguration {

	/**
	 * The lock every tick takes before running, shared through the database.
	 *
	 * <p>One instance is the deployment today; the lock is what makes that an invariant
	 * rather than an assumption.
	 *
	 * <p>The {@code shedLock} collection is created by the provider — deliberately outside
	 * the missing-collection launch guard, which covers the agent's own stores.
	 */
	@Bean
	LockProvider lockProvider(MongoTemplate mongo) {
		return new MongoLockProvider(mongo.getDb());
	}

	@Bean
	Platform platform() {
		return Platform.current();
	}

	/**
	 * The first run at boot, which the cron conversion silently dropped: a fixed-rate
	 * schedule fired immediately at startup, cron waits for its boundary — up to an hour
	 * for the calendar sweep, the deploy window in which a cold store answers wrongly.
	 *
	 * <p>Each tick is invoked once through its bean, so the lock and every owed-check apply as
	 * on a boundary: a warm calendar is not re-swept, a warm cache costs one refetch window.
	 */
	@Bean
	ApplicationRunner bootTicks(ObjectProvider<EarningsCalendarScheduleService> calendar,
			ObjectProvider<TradeHistorySyncScheduleService> sync,
			ObjectProvider<EarningsScheduleService> earnings,
			ObjectProvider<MonitorScheduleService> monitor,
			ObjectProvider<ReminderScheduleService> reminders,
			ObjectProvider<PowerScheduleService> power,
			ObjectProvider<DailyPnlNoticeService> pnlNotice,
			ObjectProvider<ReportScheduleService> reportSchedule,
			ObjectProvider<SessionExpiryScheduleService> sessionExpiry,
			SessionExpiryProperties expiry) {
		return args -> {
			// First and out of order on purpose: two local file reads, warmed by nothing. The
			// ticks below run on this thread and reach the network, so a machine booting on
			// battery starts its clock before they take their time.
			bootTick("power watch", power, PowerScheduleService::tick);
			// A local file read too. Records the sign-in in use, so its countdown starts at boot.
			// Skipped where the timer is off: the dev profile reads the real session file and
			// carries the real bot token, so a boot tick there would push a second reminder.
			if (!"-".equals(expiry.cron())) {
				bootTick("session expiry", sessionExpiry, SessionExpiryScheduleService::tick);
			}
			// Calendar before the digest tick, sync before the monitor: each later tick reads
			// what an earlier one warms.
			bootTick("earnings calendar sweep", calendar, EarningsCalendarScheduleService::sweep);
			bootTick("trade history sync", sync, TradeHistorySyncScheduleService::sync);
			bootTick("earnings tick", earnings, EarningsScheduleService::tick);
			bootTick("monitor cycle", monitor, MonitorScheduleService::runScheduledCycle);
			// Last, and after the calendar: a reminder resolves against dates the sweep above
			// has just warmed, and a restart inside a grace window must not lose the one it owes.
			bootTick("reminder evaluation", reminders, ReminderScheduleService::evaluate);
			// Only ever sends after the close, so this is a no-op on a daytime start and the
			// day's notice on a restart that happened between the close and midnight — the one
			// window where the cron has already been and gone.
			bootTick("daily P/L notice", pnlNotice, DailyPnlNoticeService::tick);
			// Finds nothing due by construction: its window opens at boot, which is what keeps a
			// firing missed while the host was off from being caught up here.
			bootTick("report schedule", reportSchedule, ReportScheduleService::tick);
		};
	}

	/**
	 * Runs one boot tick, swallowing everything.
	 *
	 * <p>The ticks catch their own failures, but the lock advice around them does not: an
	 * ApplicationRunner that throws aborts the launch, and at boot the network is routinely
	 * down for the first half-minute — a lock that cannot be taken would cost the deploy.
	 */
	private static <T> void bootTick(String what, ObjectProvider<T> provider,
			Consumer<T> tick) {
		try {
			provider.ifAvailable(tick);
		}
		catch (RuntimeException ex) {
			log.warn("Boot {} skipped: {}: {}", what, ex.getClass().getSimpleName(),
					ex.getMessage());
		}
	}

	/**
	 * The one zone every cron expression is read in.
	 *
	 * <p>A {@code CronTrigger} built without an explicit zone evaluates in the scheduler
	 * clock's, so setting that clock here makes every bare {@code cron} annotation
	 * market-hours-zone time — the agent's one civil zone, with no per-annotation zone to forget.
	 *
	 * <p>Derived from the UTC clock bean, the same way the monitor's journal clock is.
	 */
	@Bean
	ThreadPoolTaskSchedulerCustomizer schedulerZone(Clock clock, AgentProperties properties) {
		return scheduler -> scheduler.setClock(
				clock.withZone(ZoneId.of(properties.marketHours().zone())));
	}

	@Bean
	TelegramClient telegramClient(ChatProperties chat,
			UsageRecorderService usage) {
		// One client for both directions. Outbound alerts and inbound questions share a token, so
		// binding them to different property names would let the two halves disagree about which
		// bot they are.
		TelegramClient client = new TelegramClient(chat.token(), chat.pollTimeout(),
				chat.replyTimeout(), chat.sendRetries(), chat.sendRetryBackoff());
		client.recordUsageWith(method -> usage.record(UsageKind.HTTP, method, "telegram"));
		return client;
	}

	@Bean
	AlertDeliveryService alertDelivery(TelegramClient telegram,
			ChatProperties chat,
			LiveSettings settings, DesktopNotifierService desktop, BrowserPushService browser,
			@Value("${agent.currency:EUR}") String currency, ScClient client) {
		// The client knows whether this run reads fixtures; delivery inherits that so fixture
		// data can never reach a real chat, however the rest of the wiring is configured.
		AlertDeliveryService delivery = new AlertDeliveryService(telegram,
				new ChatAuthorisationService(chat.id()), new AlertTextService(),
				chat.id(), currency, desktop, client.isOffline(),
				() -> {
					AlertsProperties alerts = settings.get(AlertsProperties.class);
					return new AlertDeliveryService.Routing(Set.copyOf(alerts.desktopKinds()),
							Set.copyOf(alerts.telegramKinds()), Set.copyOf(alerts.browserKinds()));
				});
		delivery.pushToBrowsers(browser);
		return delivery;
	}

	/**
	 * The scheduled monitor is opt-out rather than always-on, because a running schedule reaches
	 * a real brokerage account. Anything that boots this application without meaning to monitor —
	 * a test, a one-shot render — sets this false.
	 *
	 * <p>Note that this also withdraws {@code monitor_run_cycle}, which is built from this
	 * bean: with the schedule off there is no manual trigger either. Every other capability is
	 * unaffected.
	 */
	@Bean
	@ConditionalOnProperty(name = "agent.monitor.enabled", havingValue = "true",
			matchIfMissing = true)
	MonitorScheduleService monitorSchedule(MonitorCycleService cycle, PortfolioService portfolio,
			AlertDeliveryService delivery, Clock clock, ZoneId localZone,
			AlertJournalRepository journal, Supplier<AgentProperties> properties,
			PriceCaptureService prices, AccountValueCaptureService accountValue,
			PositionCaptureService positions) {
		// Zoned, because the journal stamps a civil date on every entry. Everything else here reads
		// instants, which a zone cannot change.
		MonitorScheduleService schedule = new MonitorScheduleService(cycle, portfolio, delivery,
				clock.withZone(localZone),
				new RateLimitBreakerService(() -> properties.get().monitor().rateLimitCoolOff(), clock));
		// A fixture run reaches its own database, so fixture-derived alerts cannot land in the
		// live journal — the separation the output directory used to provide.
		schedule.setJournal(new AlertArchiveService(journal));
		// Attached here rather than reached from the cycle: capture consumes the snapshot the cycle
		// already made, so it belongs to whoever owns that snapshot's lifetime.
		schedule.setPrices(prices);
		schedule.setAccountValue(accountValue);
		schedule.setPositions(positions);
		return schedule;
	}

	/**
	 * The journal the monitor writes and the alert-journal report renders.
	 *
	 * <p>The index page no longer reads it: the journal is a report of its own now, linked from
	 * that page like every other, so the archive has no reason to know a database exists.
	 */
	@Bean
	AlertJournalRepository alertJournalRepository(AlertJournalDocumentRepository documents) {
		return new MongoAlertJournalRepository(documents);
	}

	/**
	 * The alert journal's own report.
	 *
	 * <p>Zoned, like the monitor above: the journal stamps its day in the civil zone, so the page
	 * for "today" has to be chosen in the same one.
	 */
	@Bean
	AlertJournalReportService alertJournalReport(AlertJournalRepository journal,
			ReportArchiveService archive, ReportRendererService renderer, Clock clock,
			ZoneId localZone, Supplier<SessionMode> sessionMode) {
		return new AlertJournalReportService(journal, archive, renderer,
				clock.withZone(localZone), sessionMode);
	}

	/**
	 * How anything scheduled asks what the CLI session may do.
	 *
	 * <p>A bean rather than a lambda per caller: it was written inline for the report schedule,
	 * and the alert journal needs the same answer for the same badge.
	 *
	 * <p>UNKNOWN where the broker or the detector is absent — a failure to determine is not a
	 * determination of safety.
	 */
	@Bean
	Supplier<SessionMode> scheduledSessionMode(ObjectProvider<ScClient> client,
			ObjectProvider<SessionModeDetectorService> modes) {
		return () -> {
			ScClient broker = client.getIfAvailable();
			SessionModeDetectorService detector = modes.getIfAvailable();
			return Objects.isNull(broker) || Objects.isNull(detector)
					? SessionMode.UNKNOWN : detector.detect(broker).session();
		};
	}

	/**
	 * Durable, always.
	 *
	 * <p>{@code UsageRecorderService.inMemory} still exists for tests, and this used to fall back to it
	 * when no database was configured — a tally that silently meant "since the last restart".
	 */
	@Bean
	UsageRecorderService usageRecorder(Clock clock, ZoneId localZone,
			UsageEventDocumentRepository documents) {
		// Zoned: the recorder buckets by civil day, and UsageTools reads those buckets back with the
		// same zone. A UTC bucket would roll the day over mid-evening here.
		// One place knows how to wire both directions.
		return MongoUsageEventRepository.recorderFor(documents, clock.withZone(localZone));
	}

	/**
	 * Written, wired to nothing, and shipped that way: every report rendered without logos while
	 * a complete implementation sat unused. Null when disabled — ReportTools renders logo-less.
	 */
	@Bean
	@ConditionalOnProperty(name = "agent.reports.logos-enabled", havingValue = "true",
			matchIfMissing = true)
	LogoCache logoCache(
			@Value("${agent.reports.logo-cache-dir}") Path directory,
			@Value("${agent.reports.logo-url-template}") String urlTemplate,
			@Value("${agent.reports.logo-max-bytes}") long maxBytes,
			@Value("${agent.reports.logo-timeout}") Duration timeout) {
		return new LogoCache(directory, urlTemplate, maxBytes, timeout);
	}

	@Bean
	ReportTools reportTools(PortfolioService portfolio, ReportRendererService renderer,
			ReportArchiveService archive, Clock clock, ZoneId localZone, ScClient client,
			TradeNormaliserService trades,
			RealizedLedgerService ledger, IncomeHistoryRepository income,
			ObjectProvider<LogoCache> logos,
			ObjectProvider<AlertDeliveryService> delivery, PriceWindowService prices,
			ProjectionService projection, EarningsReactionReportService reactions,
			EarningsCalendarRepository calendar,
			@Value("${agent.reports.upcoming-earnings-within}") Duration upcomingWithin) {
		// Zoned: every use of the clock in here is the date and time stamped on a rendered report.
		ReportTools tools = new ReportTools(portfolio, renderer, archive, clock.withZone(localZone),
				client, trades, ledger, income, logos.getIfAvailable(), delivery.getIfAvailable());
		// What replaced one broker quote per tracked name: the brief's change columns now read the
		// price store, which is why a brief costs the portfolio read and nothing more.
		tools.setPrices(prices);
		tools.setProjection(projection);
		tools.setReactions(reactions);
		tools.setCalendar(calendar, upcomingWithin);
		return tools;
	}

	@Bean
	FinanceClient financeClient(@Value("${agent.market.api-key:}") String apiKey,
			@Value("${agent.market.timeout:10s}") Duration timeout,
			@Value("${agent.market.min-request-interval:1100ms}") Duration minInterval,
			UsageRecorderService usage) {
		FinanceClient client = new FinanceClient(apiKey, timeout, minInterval);
		client.recordUsageWith(name -> usage.record(UsageKind.HTTP, name, "market"));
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
			EarningsCalendarSweepService calendar, Supplier<EarningsProperties> earnings, Clock clock,
			AgentProperties properties, EarningsReactionService reactions,
			Supplier<EarningsReactionProperties> reactionSettings) {
		// The exchange's zone, not the machine's: the configured times are Berlin local, and a
		// travelling laptop must not move when the digest fires.
		return new EarningsScheduleService(digest, calendar, delivery, earnings, reactions,
				reactionSettings, clock,
				ZoneId.of(properties.marketHours().zone()));
	}

	/**
	 * Opt-out like the digest above, and for the same reason: a running schedule writes to a real
	 * chat. The notice is the one pushed message that may carry a euro figure, so switching it off
	 * is switching off the only one.
	 */
	@Bean
	@ConditionalOnProperty(name = "agent.pnl-notice.enabled", havingValue = "true",
			matchIfMissing = true)
	DailyPnlNoticeService dailyPnlNotice(TradeNormaliserService trades, ScClient client,
			RealizedLedgerService ledger, AlertDeliveryService delivery,
			LiveSettings settings, Clock clock,
			AgentProperties properties, @Value("${agent.currency}") String currency) {
		// The exchange's zone for the weekday gate, the clock's own date for the day reported —
		// see DailyPnlNoticeService#runIfDue for why the two may not be swapped.
		return new DailyPnlNoticeService(trades, client, ledger, delivery,
				() -> settings.get(PnlNoticeProperties.class), clock,
				ZoneId.of(properties.marketHours().zone()),
				() -> settings.get(AgentProperties.class).marketHours().close(), currency);
	}

	/**
	 * The broker session's end: a reminder before it and a notice when it has happened. Always
	 * built; {@code cron: "-"} turns the timer off, as the test and dev profiles do.
	 */
	@Bean
	SessionExpiryService sessionExpiry(Supplier<SessionExpiryProperties> expiry,
			AgentProperties properties) {
		return new SessionExpiryService(() -> expiry.get().lifetime(), () -> expiry.get().remindBefore(),
				ZoneId.of(properties.marketHours().zone()));
	}

	@Bean
	SessionExpiryScheduleService sessionExpirySchedule(SessionFileModeService sessionFile,
			SessionSightingRepository sightings, SessionExpiryService decisions,
			AlertDeliveryService delivery, Clock clock) {
		return new SessionExpiryScheduleService(sessionFile, sightings, decisions, delivery, clock);
	}

	/**
	 * Reports that write themselves on their own crons, Berlin wall time.
	 *
	 * <p>Always built; {@code tick: "-"} is the off switch for a whole context, per-kind
	 * {@code enabled} for one report.
	 */
	@Bean
	ReportScheduleService reportSchedule(ReportTools reports, CashFlowReportService cashFlow,
			EarningsReactionReportService reactions, ReportArchiveService archive,
			Supplier<ScheduledReportsProperties> properties, ChatProviderRegistryService providers,
			ChatAuditService audit, Supplier<SessionMode> sessionMode, Clock clock,
			AgentProperties agent, AlertJournalReportService alerts,
			ObjectProvider<JobMonitorService> jobs) {
		ReportScheduleService schedule = new ReportScheduleService(reports, cashFlow, reactions,
				archive, alerts, properties, providers, audit, sessionMode, clock,
				ZoneId.of(agent.marketHours().zone()));
		// Each report's run goes on the Jobs page beside the tick that runs it.
		schedule.recordRunsWith(jobs);
		return schedule;
	}

	@Bean
	BackgroundStatusService backgroundStatusService(
			ObjectProvider<PollerSupervisorService> supervisor,
			ObjectProvider<ChatBridgeStatusService> chatPoller,
			TelegramClient telegram, FinanceClient finance,
			ObjectProvider<EarningsScheduleService> earningsSchedule,
			ReportArchiveService reports,
			@Value("${agent.monitor.enabled:true}") boolean monitorEnabled,
			TradeNormaliserService trades,
			@Value("${agent.broker.history-sync-cron}") String historySyncCron,
			EarningsCalendarRepository calendar,
			// Optional providers: the status read must degrade to "cannot tell", never fail.
			ObjectProvider<SessionModeDetectorService> modes, ObjectProvider<ScClient> scClient,
			ObjectProvider<ReminderScheduleService> reminderSchedule,
			ReminderRepository reminders,
			ObjectProvider<PowerScheduleService> powerSchedule, PowerSourceService powerSource,
			ObjectProvider<ReportScheduleService> reportSchedule, Clock clock,
			AgentProperties agent, ObjectProvider<SettingsService> settings) {
		BackgroundStatusService status = new BackgroundStatusService(supervisor, chatPoller,
				telegram, finance, earningsSchedule, reports.root(), monitorEnabled, trades,
				calendar, CronCadence.of(historySyncCron), modes, scClient, reminderSchedule, reminders,
				powerSchedule, powerSource);
		status.setReportSchedule(reportSchedule,
				clock.withZone(ZoneId.of(agent.marketHours().zone())));
		status.setSettings(settings);
		return status;
	}
}
