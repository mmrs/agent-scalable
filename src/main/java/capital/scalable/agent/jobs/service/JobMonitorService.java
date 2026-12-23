package capital.scalable.agent.jobs.service;

import capital.scalable.agent.jobs.Switchable;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.TaskDecorator;
import org.springframework.util.ErrorHandler;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.Task;
import org.springframework.scheduling.config.TaskExecutionOutcome;
import org.springframework.scheduling.config.TriggerTask;
import org.springframework.scheduling.support.CronExpression;

import capital.scalable.agent.config.JobsProperties;
import capital.scalable.agent.jobs.entity.JobRunEntity;
import capital.scalable.agent.jobs.entity.JobRunEntity.LogLine;
import capital.scalable.agent.jobs.repository.JobRunRepository;

/**
 * What each scheduled job did and will do, for the console's Jobs page.
 *
 * <p>The schedule and the next run come from Spring's own registry. Runs are recorded by a task
 * decorator on the scheduler, with the warnings each logged: most jobs here catch their own
 * failures to stay scheduled, so a logged warning is how a failed run shows.
 *
 * <p>Each run is kept in {@code job_runs} for {@code agent.jobs.keep-runs-for}, so the history
 * survives a restart. The last day's runs are also held here, loaded once from that collection,
 * so the page can refresh every second without a database read.
 */
public class JobMonitorService implements DisposableBean {

	/** The span the page's day counts cover. */
	private static final Duration DAY = Duration.ofDays(1);

	/** Log lines kept per run, and shown per job. */
	private static final int KEPT = 10;

	private static final Logger LOG = LoggerFactory.getLogger(JobMonitorService.class);

	/** The longest log message kept, so one stack-sized message cannot fill the page. */
	private static final int LONGEST = 300;

	/** The jobs in plain words; any other shows as its class and method. */
	private static final Map<String, String> NAMES = Map.ofEntries(
			Map.entry("MonitorScheduleService", "📈 Monitor cycle"),
			Map.entry("SessionIngestService", "🔐 Session mode check"),
			Map.entry("TradeHistorySyncScheduleService", "🔄 Trade history sync"),
			Map.entry("EarningsScheduleService", "📅 Earnings digest"),
			Map.entry("EarningsCalendarScheduleService", "🗓️ Earnings calendar"),
			Map.entry("DailyPnlNoticeService", "💶 P/L notice"),
			Map.entry("ResearchScheduleService", "📄 Scheduled reports"),
			Map.entry("ReminderScheduleService", "⏰ Reminders"),
			Map.entry("SessionExpiryScheduleService", "🔑 Session expiry check"),
			Map.entry("PowerScheduleService", "🔌 Power watch"),
			Map.entry("SettingsService", "⚙️ Settings sync"));

	/**
	 * The order the page lists jobs in, fixed so a refresh never moves one: frequent ones first.
	 * A job not named here follows, in the scheduler's own order.
	 */
	private static final List<String> ORDER = List.of("MonitorScheduleService", "PowerScheduleService",
			"SettingsService", "ReminderScheduleService", "EarningsScheduleService", "ResearchScheduleService",
			"SessionExpiryScheduleService", "TradeHistorySyncScheduleService",
			"EarningsCalendarScheduleService", "DailyPnlNoticeService");

	/** One run of a job. */
	public record Run(Instant start, Duration took, String outcome, String note) {
	}

	/** How a job's runs went over the last day. */
	public record Day(long runs, long warned, long failed) {
	}

	/** A job as the page shows it. {@code state} is running, ok, warn, error, waiting or off. */
	public record Job(String key, String name, String schedule, Instant next, String state, Run last,
			List<Run> runs, List<LogLine> logs, Day day, boolean hostsRunning) {
	}

	/** A job's state besides its last outcome: running now, never run yet, or switched off. */
	public static final String RUNNING = "running";

	public static final String WAITING = "waiting";

	public static final String OFF = "off";

	/** How a run ended, as an owner states it; stored as its lower-case name. */
	public enum Outcome {
		OK, WARN, ERROR;

		public String stored() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/**
	 * A job that runs inside another, such as one scheduled report inside the report tick, as its
	 * owner describes it. The page reads only this description, never the owner.
	 */
	public record InnerJob(String key, String name, List<String> crons, boolean enabled) {
	}

	/** One owner's inner jobs, their crons parsed once, and the zone they are read in. */
	private record Described(List<InnerJob> jobs, Map<String, List<CronExpression>> crons, ZoneId zone) {
	}

	/** An inner run in progress; {@link #finish} ends it once, with the outcome its owner states. */
	public final class InnerRun {

		private final Current run;

		private boolean done;

		private InnerRun(Current run) {
			this.run = run;
		}

		/**
		 * Ends the run with the outcome its owner states, raised to a warning if it logged one: a
		 * logged warning is how a failed run shows, here as anywhere. A second call does nothing.
		 */
		public void finish(Outcome stated, String note) {
			if (this.done) {
				return;
			}
			this.done = true;
			boolean warned = stated == Outcome.OK && this.run.warnings > 0;
			Outcome outcome = warned ? Outcome.WARN : stated;
			JobMonitorService.this.current.set(this.run.outer);
			if (Objects.isNull(this.run.outer)) {
				JobMonitorService.this.current.remove();
			}
			// Kept before it stops reading as running, so the page never shows the previous outcome.
			keep(this.run.key, this.run.start, outcome.stored(), warned ? this.run.firstWarning : note,
					this.run.logs);
			JobMonitorService.this.running.remove(this.run.key);
		}
	}

	/** A run in progress on this thread, collecting what it logs. */
	private static final class Current {

		/** The run this one is nested in, which takes back the thread's logs when this one ends. */
		Current outer;

		final String key;

		final Instant start;

		int warnings;

		Throwable error;

		String firstWarning;

		final List<LogLine> logs = new ArrayList<>();

		Current(String key, Instant start) {
			this.key = key;
			this.start = start;
		}
	}

	/** This monitor's run on this thread; per instance, so two monitors never share a run. */
	private final ThreadLocal<Current> current = new ThreadLocal<>();

	private final ObjectProvider<ScheduledTaskHolder> holders;

	private final Clock clock;

	private final JobRunRepository runs;

	private final Supplier<JobsProperties> properties;

	/** Jobs run inside others, by the key of the job that hosts them, as last described. */
	private final Map<String, Described> inner = new ConcurrentHashMap<>();

	/** Whether a history read was tried yet, which the first finished run does whatever its save did. */
	private volatile boolean readTried;

	/** The inner jobs whose stored history has been loaded. */
	private final Set<String> loaded = ConcurrentHashMap.newKeySet();

	private final Map<String, Current> running = new ConcurrentHashMap<>();

	/** Each job's runs of the last day, and at least its last few, newest first. */
	private final Map<String, Deque<JobRunEntity>> recent = new ConcurrentHashMap<>();

	private volatile boolean warmed;

	private final Appender appender = new Appender();

	public JobMonitorService(ObjectProvider<ScheduledTaskHolder> holders, Clock clock,
			JobRunRepository runs, Supplier<JobsProperties> properties) {
		this.holders = holders;
		this.clock = clock;
		this.runs = runs;
		this.properties = properties;
		if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
			this.appender.setContext(context);
			this.appender.setName("jobs");
			this.appender.start();
			context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(this.appender);
		}
	}

	@Override
	public void destroy() {
		if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
			context.getLogger(Logger.ROOT_LOGGER_NAME).detachAppender(this.appender);
		}
		this.appender.stop();
	}

	/**
	 * Replaces the description of the inner jobs one owner runs. Pushed by the owner, so the page
	 * never calls into it; their stored runs load on a scheduler thread, as the next run finishes.
	 */
	public void describeInnerJobs(String host, List<InnerJob> jobs, ZoneId zone) {
		Map<String, List<CronExpression>> parsed = new HashMap<>();
		for (InnerJob job : jobs) {
			parsed.put(job.key(), job.crons().stream().map(cron -> {
				try {
					return CronExpression.parse(cron);
				}
				catch (IllegalArgumentException ex) {
					return null;
				}
			}).filter(Objects::nonNull).toList());
		}
		this.inner.put(host, new Described(List.copyOf(jobs), Map.copyOf(parsed), zone));
	}

	/** Loads each described inner job's stored runs once; one that fails is tried again later. */
	private void loadInner() {
		this.inner.values().forEach(described -> described.jobs().forEach(job -> {
			if (this.loaded.add(job.key())) {
				try {
					this.runs.findTop10ByJobOrderByStartDesc(job.key()).forEach(run -> remember(run, true));
				}
				catch (RuntimeException ex) {
					this.loaded.remove(job.key());
				}
			}
		}));
	}

	/**
	 * Starts a run of an inner job on this thread. What it logs is its own, not the enclosing job's,
	 * until {@link InnerRun#finish}; meanwhile the page shows it running.
	 */
	public InnerRun startInner(String key) {
		Current run = new Current(key, this.clock.instant());
		run.outer = this.current.get();
		this.current.set(run);
		this.running.put(key, run);
		return new InnerRun(run);
	}

	/** Wraps every scheduled run, so its start, length, outcome and warnings are kept. */
	public TaskDecorator decorator() {
		return runnable -> () -> {
			String key = keyOf(String.valueOf(runnable));
			if (tasks().stream().map(ScheduledTask::getTask)
					.anyMatch(task -> isOff(task) && key.equals(String.valueOf(task.getRunnable())))) {
				runnable.run();   // only looking whether it was switched on again
				return;
			}
			Current current = new Current(key, this.clock.instant());
			this.current.set(current);
			this.running.put(key, current);
			try {
				runnable.run();
			}
			catch (RuntimeException | Error ex) {
				current.error = ex;
				throw ex;
			}
			finally {
				this.current.remove();
				finish(current);
				this.running.remove(key);
			}
		};
	}

	/**
	 * The scheduler's error handler: Spring catches what a job throws before the decorator could
	 * see it, so this marks the run failed, then logs it as Spring's own handler would.
	 */
	public ErrorHandler errorHandler() {
		return error -> {
			Current run = this.current.get();
			if (Objects.nonNull(run)) {
				run.error = error;
			}
			LOG.error("Scheduled job failed", error);
		};
	}

	/** Keeps the run; a failed write is logged and the job goes on, its run simply not kept. */
	private void finish(Current current) {
		String outcome = (Objects.nonNull(current.error) ? Outcome.ERROR
				: current.warnings > 0 ? Outcome.WARN : Outcome.OK).stored();
		String note = Objects.nonNull(current.error) ? current.error.getClass().getSimpleName()
				: current.warnings > 0 ? current.firstWarning : "";
		keep(current.key, current.start, outcome, note, current.logs);
	}

	/** The one way a run is kept: in memory for the page, and in the store for after a restart. */
	private void keep(String key, Instant start, String outcome, String note, List<LogLine> logs) {
		JobRunEntity run = new JobRunEntity(UUID.randomUUID().toString(), key, start,
				Duration.between(start, this.clock.instant()).toMillis(), outcome,
				Objects.toString(note, ""), List.copyOf(logs), start.plus(this.properties.get().keepRunsFor()));
		remember(run, false);
		try {
			this.runs.save(run);
		}
		catch (RuntimeException ex) {
			LOG.info("Job run not kept ({}): {}", key, ex.getClass().getSimpleName());
			if (this.readTried) {
				return;
			}
		}
		// Tried once whatever the save did, since a store can answer reads while it refuses writes;
		// after that only once a write has gone through, so an unreachable store costs a job its
		// own save, never a string of history reads besides.
		this.readTried = true;
		warm();
		loadInner();
	}

	/** Loads the last day's runs, and each job's last few, once; a failed load is tried again. */
	private synchronized void warm() {
		if (this.warmed) {
			return;
		}
		try {
			this.runs.findByStartAfterOrderByStartDesc(this.clock.instant().minus(DAY))
					.forEach(run -> remember(run, true));
			for (ScheduledTask task : tasks()) {
				this.runs.findTop10ByJobOrderByStartDesc(String.valueOf(task.getTask().getRunnable()))
						.forEach(run -> remember(run, true));
			}
			this.warmed = true;
		}
		catch (RuntimeException ex) {
			LOG.info("Job history not loaded yet: {}", ex.getClass().getSimpleName());
		}
	}

	/**
	 * Adds a run in start order and lets go of what is older than a day beyond the last few. A run
	 * just finished is the newest and goes on the front; one loaded from the store is placed.
	 */
	private void remember(JobRunEntity run, boolean loaded) {
		Deque<JobRunEntity> kept = this.recent.computeIfAbsent(run.job(), ignored -> new ArrayDeque<>());
		synchronized (kept) {
			if (!loaded && (kept.isEmpty() || !run.start().isBefore(kept.peekFirst().start()))) {
				kept.addFirst(run);
			}
			else if (kept.stream().noneMatch(each -> each.id().equals(run.id()))) {
				List<JobRunEntity> sorted = new ArrayList<>(kept);
				sorted.add(run);
				sorted.sort(Comparator.comparing(JobRunEntity::start).reversed());
				kept.clear();
				kept.addAll(sorted);
			}
			Instant since = this.clock.instant().minus(DAY);
			while (kept.size() > KEPT && kept.peekLast().start().isBefore(since)) {
				kept.removeLast();
			}
		}
	}

	/**
	 * A job's last few runs, its day's counts, and the warnings the day logged, newest first: a job
	 * that runs every minute has a warning on its count long after the run drops out of the last few.
	 */
	private record Recent(List<JobRunEntity> last, Day day, List<LogLine> logs) {
	}

	private Recent recentOf(String key) {
		Deque<JobRunEntity> kept = this.recent.get(key);
		if (Objects.isNull(kept)) {
			return new Recent(List.of(), new Day(0, 0, 0), List.of());
		}
		Instant since = this.clock.instant().minus(DAY);
		synchronized (kept) {
			List<JobRunEntity> last = new ArrayList<>();
			List<LogLine> logs = new ArrayList<>();
			long runs = 0;
			long warned = 0;
			long failed = 0;
			for (JobRunEntity run : kept) {
				if (last.size() < KEPT) {
					last.add(run);
				}
				// Every run held is the day's or one of the last few, so every one may speak.
				if (logs.size() < KEPT) {
					Objects.requireNonNullElse(run.logs(), List.<LogLine>of()).stream()
							.limit(KEPT - logs.size()).forEach(logs::add);
				}
				if (run.start().isAfter(since)) {
					runs++;
					warned += Outcome.WARN.stored().equals(run.outcome()) ? 1 : 0;
					failed += Outcome.ERROR.stored().equals(run.outcome()) ? 1 : 0;
				}
			}
			return new Recent(last, new Day(runs, warned, failed), logs);
		}
	}

	/**
	 * The job a scheduled runnable belongs to, named by its class and method. Spring's wrappers
	 * print the method they wrap, so the qualified name is found inside whatever is passed.
	 */
	private String keyOf(String printed) {
		for (ScheduledTask task : tasks()) {
			String key = String.valueOf(task.getTask().getRunnable());
			if (printed.contains(key)) {
				return key;
			}
		}
		return printed;
	}

	private List<ScheduledTask> tasks() {
		return this.holders.orderedStream().flatMap(holder -> holder.getScheduledTasks().stream())
				.distinct().toList();
	}

	/**
	 * Every scheduled job, always in the same order, from one copy of what is running. Reads memory
	 * only: stored history loads on a scheduler thread as runs finish, so a page refreshing every
	 * second never waits on the database.
	 */
	public List<Job> jobs() {
		Map<String, Current> runningNow = Map.copyOf(this.running);
		List<Job> jobs = new ArrayList<>();
		for (ScheduledTask scheduled : tasks()) {
			Task task = scheduled.getTask();
			String key = String.valueOf(task.getRunnable());
			Recent recent = recentOf(key);
			List<JobRunEntity> stored = recent.last();
			List<Run> history = stored.stream().map(run -> new Run(run.start(),
					Duration.ofMillis(run.tookMillis()), run.outcome(), run.note())).toList();
			List<LogLine> logs = recent.logs();
			Run last = history.isEmpty() ? lastFromSpring(task) : history.getFirst();
			String state = runningNow.containsKey(key) ? RUNNING : isOff(task) ? OFF
					: Objects.isNull(last) ? WAITING : last.outcome();
			// Known from the runs themselves: a nested run names the run it is inside.
			boolean hostsRunning = runningNow.values().stream()
					.anyMatch(run -> Objects.nonNull(run.outer) && run.outer.key.equals(key));
			jobs.add(new Job(key, name(key), schedule(task), isOff(task) ? null : next(scheduled), state, last, history, logs,
					recent.day(), hostsRunning));
		}
		jobs.addAll(innerJobs(runningNow));
		jobs.sort(Comparator.comparingInt((Job job) -> rankOf(job.key())));
		return jobs;
	}

	/** Before any run was kept, Spring's own last outcome, which knows only thrown errors. */
	private static Run lastFromSpring(Task task) {
		TaskExecutionOutcome outcome = task.getLastExecutionOutcome();
		if (Objects.isNull(outcome) || Objects.isNull(outcome.executionTime())) {
			return null;
		}
		String state = switch (outcome.status()) {
			case ERROR -> Outcome.ERROR.stored();
			case STARTED -> RUNNING;
			default -> Outcome.OK.stored();
		};
		return new Run(outcome.executionTime(), null, state,
				Objects.isNull(outcome.throwable()) ? "" : outcome.throwable().getClass().getSimpleName());
	}

	private static Instant next(ScheduledTask task) {
		try {
			return task.nextExecution();
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	/** Its place in {@link #ORDER}; an inner report job sits right after the report schedule. */
	static int rankOf(String key) {
		if (key.startsWith(REPORT_PREFIX)) {
			return ORDER.indexOf("ResearchScheduleService") * 2 + 1;
		}
		String[] parts = key.split("\\.");
		int at = parts.length < 2 ? -1 : ORDER.indexOf(parts[parts.length - 2]);
		return (at < 0 ? ORDER.size() : at) * 2;
	}

	/** The key prefix of a report's own runs in {@code job_runs}. */
	public static final String REPORT_PREFIX = "report.";

	/** The inner jobs from their owners' last description; nothing here calls an owner. */
	private List<Job> innerJobs(Map<String, Current> runningNow) {
		List<Job> jobs = new ArrayList<>();
		for (Described described : this.inner.values()) {
			ZonedDateTime now = this.clock.instant().atZone(described.zone());
			for (InnerJob each : described.jobs()) {
				Recent recent = recentOf(each.key());
				List<Run> history = recent.last().stream().map(run -> new Run(run.start(),
						Duration.ofMillis(run.tookMillis()), run.outcome(), run.note())).toList();
				List<LogLine> logs = recent.logs();
				Run last = history.isEmpty() ? null : history.getFirst();
				String state = runningNow.containsKey(each.key()) ? RUNNING : !each.enabled() ? OFF
						: Objects.isNull(last) ? WAITING : last.outcome();
				Instant next = each.enabled() ? described.crons().getOrDefault(each.key(), List.of()).stream()
						.map(cron -> cron.next(now)).filter(Objects::nonNull).min(Comparator.naturalOrder())
						.map(ZonedDateTime::toInstant).orElse(null) : null;
				jobs.add(new Job(each.key(), each.name(), each.crons().isEmpty() ? "no schedule"
						: "cron " + String.join(" · ", each.crons()), next, state, last, history, logs,
						recent.day(), false));
			}
		}
		return jobs;
	}

	static String name(String key) {
		String[] parts = key.split("\\.");
		if (parts.length < 2) {
			return key;
		}
		String type = parts[parts.length - 2];
		return NAMES.getOrDefault(type, type + "." + parts[parts.length - 1]);
	}

	private static boolean isOff(Task task) {
		return task instanceof TriggerTask live && live.getTrigger() instanceof Switchable trigger && !trigger.enabled();
	}

	private static String schedule(Task task) {
		return switch (task) {
			case CronTask cron -> "cron " + cron.getExpression();
			case IntervalTask interval -> "every " + interval.getIntervalDuration().toString()
					.substring(2).toLowerCase(Locale.ROOT);
			case TriggerTask live -> live.getTrigger().toString();
			default -> "";
		};
	}

	/**
	 * Takes the agent's warnings and errors, and gives each to the run it happened in. Unsynchronized:
	 * it sees every event in the process, and touches only this thread's run.
	 */
	private final class Appender extends UnsynchronizedAppenderBase<ILoggingEvent> {

		@Override
		protected void append(ILoggingEvent event) {
			if (!event.getLevel().isGreaterOrEqual(Level.WARN)
					|| !event.getLoggerName().startsWith("capital.scalable.agent.")) {
				return;
			}
			Current current = JobMonitorService.this.current.get();
			if (Objects.isNull(current)) {
				return;
			}
			String message = Objects.toString(event.getFormattedMessage(), "");
			if (message.length() > LONGEST) {
				message = message.substring(0, LONGEST) + "…";
			}
			current.warnings++;
			if (Objects.isNull(current.firstWarning)) {
				current.firstWarning = message;
			}
			if (current.logs.size() < KEPT) {
				current.logs.add(new LogLine(Instant.ofEpochMilli(event.getTimeStamp()),
						event.getLevel().toString(), message));
			}
		}
	}
}
