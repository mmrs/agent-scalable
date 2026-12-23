package capital.scalable.agent.ingest.service;

import capital.scalable.agent.schedule.service.RateLimitBreakerService;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Objects;
import java.util.function.Supplier;

import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import capital.scalable.agent.config.IngestCadenceFloor;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.schedule.service.MonitorScheduleService;
import capital.scalable.agent.ingest.service.TradeHistorySyncScheduleService;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Service;

/**
 * Registers the three ingests on cadences read live from the settings, under the same locks the
 * annotated tickers used, so one instance runs a tick at a time across instances.
 *
 * <p>The cron keys are the settings' own: {@code agent.ingest.snapshot.cron} for the snapshot,
 * {@code agent.ingest.transactions.cron} for the transactions and {@code agent.ingest.session.cron}
 * for the session mode.
 */
@Service
public class IngestSchedulerService implements SchedulingConfigurer {

	public static final String SNAPSHOT_CRON = IngestCadenceFloor.SNAPSHOT_CRON;

	public static final String TRANSACTIONS_CRON = IngestCadenceFloor.TRANSACTIONS_CRON;

	public static final String SESSION_CRON = IngestCadenceFloor.SESSION_CRON;

	/** Triggered jobs registered here; the scheduler pool must have a thread for each. */
	public static final int LIVE_JOBS = 3;

	private static final Logger log = LoggerFactory.getLogger(IngestSchedulerService.class);

	private final ObjectProvider<MonitorScheduleService> monitor;

	private final ObjectProvider<TradeHistorySyncScheduleService> sync;

	private final ObjectProvider<SessionIngestService> session;

	/** The session check keeps to the pause the other two keep to themselves. */
	private final RateLimitBreakerService breaker;

	private final ObjectProvider<SettingsService> settings;

	private final Environment environment;

	private final LockingTaskExecutor locks;

	private final Duration lockAtMostFor;

	private final Clock clock;

	private final ZoneId zone;

	public IngestSchedulerService(ObjectProvider<MonitorScheduleService> monitor,
			ObjectProvider<TradeHistorySyncScheduleService> sync, ObjectProvider<SessionIngestService> session,
			RateLimitBreakerService breaker, ObjectProvider<SettingsService> settings, Environment environment,
			LockProvider lockProvider,
			@Value("${agent.schedule.lock-at-most-for}") Duration lockAtMostFor, Clock clock, ZoneId localZone) {
		this.monitor = monitor;
		this.sync = sync;
		this.session = session;
		this.breaker = breaker;
		this.settings = settings;
		this.environment = environment;
		this.locks = new DefaultLockingTaskExecutor(lockProvider);
		this.lockAtMostFor = lockAtMostFor;
		this.clock = clock;
		this.zone = localZone;
	}

	@Override
	public void configureTasks(ScheduledTaskRegistrar registrar) {
		MonitorScheduleService snapshot = this.monitor.getIfAvailable();
		if (Objects.nonNull(snapshot)) {
			register(registrar, "monitor-cycle", SNAPSHOT_CRON, MonitorScheduleService.class, "runScheduledCycle",
					snapshot::runScheduledCycle);
		}
		TradeHistorySyncScheduleService transactions = this.sync.getIfAvailable();
		if (Objects.nonNull(transactions)) {
			register(registrar, "trade-history-sync", TRANSACTIONS_CRON, TradeHistorySyncScheduleService.class,
					"sync", transactions::sync);
		}
		SessionIngestService sessions = this.session.getIfAvailable();
		if (Objects.nonNull(sessions)) {
			register(registrar, "session-ingest", SESSION_CRON, SessionIngestService.class, "ingest",
					() -> {
						if (!this.breaker.isOpen()) {
							sessions.ingest();
						}
					});
		}
	}

	/** The cron as last synced, or the start-up value where nothing has been synced. */
	String cronOf(String key) {
		SettingsService synced = this.settings.getIfAvailable();
		Object live = Objects.isNull(synced) ? null : synced.values().get(key);
		return Objects.nonNull(live) ? live.toString() : this.environment.getProperty(key);
	}

	private void register(ScheduledTaskRegistrar registrar, String lock, String key, Class<?> owner,
			String method, Runnable body) {
		Supplier<String> cron = () -> cronOf(key);
		LiveCronTrigger trigger = new LiveCronTrigger(key, cron, this.zone);
		registrar.addTriggerTask(new Named(owner.getName() + "." + method, () -> {
			if (!trigger.enabled()) {
				return;
			}
			try {
				this.locks.executeWithLock(body, new LockConfiguration(this.clock.instant(), lock,
						this.lockAtMostFor, Duration.ZERO));
			}
			catch (RuntimeException ex) {
				// A throwing task is never rescheduled, which would end the ingest with no signal.
				log.error("Ingest {} failed", lock, ex);
			}
		}), trigger);
	}

	/** A runnable that prints as its job, which is how the Jobs page keys its history. */
	private record Named(String name, Runnable body) implements Runnable {

		@Override
		public void run() {
			this.body.run();
		}

		@Override
		public String toString() {
			return this.name;
		}
	}
}
