package capital.scalable.agent.jobs.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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
			Map.entry("TradeHistorySyncScheduleService", "🔄 Trade history sync"),
			Map.entry("EarningsScheduleService", "📅 Earnings digest"),
			Map.entry("EarningsCalendarScheduleService", "🗓️ Earnings calendar"),
			Map.entry("DailyPnlNoticeService", "💶 P/L notice"),
			Map.entry("ReportScheduleService", "📄 Scheduled reports"),
			Map.entry("ReminderScheduleService", "⏰ Reminders"),
			Map.entry("SessionExpiryScheduleService", "🔑 Session expiry check"),
			Map.entry("PowerScheduleService", "🔌 Power watch"),
			Map.entry("SettingsService", "⚙️ Settings sync"));

	/** One run of a job. */
	public record Run(Instant start, Duration took, String outcome, String note) {
	}

	/** How a job's runs went over the last day. */
	public record Day(long runs, long warned, long failed) {
	}

	/** A job as the page shows it. {@code state} is running, ok, warn, error or waiting. */
	public record Job(String key, String name, String schedule, Instant next, String state, Run last,
			List<Run> runs, List<LogLine> logs, Day day) {
	}

	/** A run in progress on this thread, collecting what it logs. */
	private static final class Current {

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

	/** Wraps every scheduled run, so its start, length, outcome and warnings are kept. */
	public TaskDecorator decorator() {
		return runnable -> () -> {
			String key = keyOf(String.valueOf(runnable));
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
				this.running.remove(key);
				finish(current);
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
		Instant end = this.clock.instant();
		String outcome = Objects.nonNull(current.error) ? "error" : current.warnings > 0 ? "warn" : "ok";
		String note = Objects.nonNull(current.error) ? current.error.getClass().getSimpleName()
				: current.warnings > 0 ? current.firstWarning : "";
		JobRunEntity run = new JobRunEntity(UUID.randomUUID().toString(), current.key, current.start,
				Duration.between(current.start, end).toMillis(), outcome, note, List.copyOf(current.logs),
				current.start.plus(this.properties.get().keepRunsFor()));
		warm();
		remember(run, false);
		try {
			this.runs.save(run);
		}
		catch (RuntimeException ex) {
			LOG.info("Job run not kept ({}): {}", current.key, ex.getClass().getSimpleName());
		}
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

	/** A job's last few runs and its day's counts, read under its lock without copying the day. */
	private record Recent(List<JobRunEntity> last, Day day) {
	}

	private Recent recentOf(String key) {
		Deque<JobRunEntity> kept = this.recent.get(key);
		if (Objects.isNull(kept)) {
			return new Recent(List.of(), new Day(0, 0, 0));
		}
		Instant since = this.clock.instant().minus(DAY);
		synchronized (kept) {
			List<JobRunEntity> last = new ArrayList<>();
			long runs = 0;
			long warned = 0;
			long failed = 0;
			for (JobRunEntity run : kept) {
				if (last.size() < KEPT) {
					last.add(run);
				}
				if (run.start().isAfter(since)) {
					runs++;
					warned += "warn".equals(run.outcome()) ? 1 : 0;
					failed += "error".equals(run.outcome()) ? 1 : 0;
				}
			}
			return new Recent(last, new Day(runs, warned, failed));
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

	/** Every scheduled job, those needing attention first, then by their next run. */
	public List<Job> jobs() {
		warm();
		List<Job> jobs = new ArrayList<>();
		for (ScheduledTask scheduled : tasks()) {
			Task task = scheduled.getTask();
			String key = String.valueOf(task.getRunnable());
			Recent recent = recentOf(key);
			List<JobRunEntity> stored = recent.last();
			List<Run> history = stored.stream().map(run -> new Run(run.start(),
					Duration.ofMillis(run.tookMillis()), run.outcome(), run.note())).toList();
			List<LogLine> logs = stored.stream().flatMap(run -> Objects.requireNonNullElse(run.logs(),
					List.<LogLine>of()).stream()).limit(KEPT).toList();
			Run last = history.isEmpty() ? lastFromSpring(task) : history.getFirst();
			String state = this.running.containsKey(key) ? "running"
					: Objects.isNull(last) ? "waiting" : last.outcome();
			jobs.add(new Job(key, name(key), schedule(task), next(scheduled), state, last, history, logs,
					recent.day()));
		}
		jobs.sort(Comparator.comparingInt((Job job) -> switch (job.state()) {
			case "error" -> 0;
			case "warn" -> 1;
			case "running" -> 2;
			default -> 3;
		}).thenComparing(Job::next, Comparator.nullsLast(Comparator.naturalOrder())));
		return jobs;
	}

	/** Before any run was kept, Spring's own last outcome, which knows only thrown errors. */
	private static Run lastFromSpring(Task task) {
		TaskExecutionOutcome outcome = task.getLastExecutionOutcome();
		if (Objects.isNull(outcome) || Objects.isNull(outcome.executionTime())) {
			return null;
		}
		String state = switch (outcome.status()) {
			case ERROR -> "error";
			case STARTED -> "running";
			default -> "ok";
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

	static String name(String key) {
		String[] parts = key.split("\\.");
		if (parts.length < 2) {
			return key;
		}
		String type = parts[parts.length - 2];
		return NAMES.getOrDefault(type, type + "." + parts[parts.length - 1]);
	}

	private static String schedule(Task task) {
		return switch (task) {
			case CronTask cron -> "cron " + cron.getExpression();
			case IntervalTask interval -> "every " + interval.getIntervalDuration().toString()
					.substring(2).toLowerCase(Locale.ROOT);
			default -> "";
		};
	}

	/** Takes the agent's warnings and errors, and gives each to the run it happened in. */
	/** Unsynchronized: it sees every event in the process, and touches only this thread's run. */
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
