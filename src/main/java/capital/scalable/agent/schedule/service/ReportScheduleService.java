package capital.scalable.agent.schedule.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.chat.service.AnswerBackendService;
import capital.scalable.agent.chat.service.ChatAuditService;
import capital.scalable.agent.chat.service.ChatProviderRegistryService;
import capital.scalable.agent.config.ScheduledReportsProperties;
import capital.scalable.agent.jobs.service.JobMonitorService;
import capital.scalable.agent.mcp.ReportTools;
import capital.scalable.agent.reports.service.AlertJournalReportService;
import capital.scalable.agent.reports.service.CashFlowReportService;
import capital.scalable.agent.reports.service.EarningsReactionReportService;
import capital.scalable.agent.reports.service.ReportArchiveService;
import capital.scalable.agent.reports.service.ReportArchiveService.Kind;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.util.StringUtils;

/**
 * Generates the reports whose cron has come round, one at a time.
 *
 * <p>One minute tick over every kind rather than a timer per kind: one lock, one thread, and a
 * window measured from the previous tick, so a firing that fell inside a long model run is found
 * by the next tick instead of skipped.
 *
 * <p>The window opens at construction, which is what keeps a firing missed while the host was off
 * from being caught up at boot — and makes the boot tick harmless.
 *
 * <p>Token-free kinds call the report tools themselves, so a scheduled report is exactly the
 * manual one. Model-backed kinds run on {@code agent.scheduled-reports.model-provider}, else the default
 * chat provider, under that provider's own allow-list.
 */
@Slf4j
public class ReportScheduleService {

	/** How the last scheduled run of a kind ended. */
	public record Outcome(ZonedDateTime at, String text) {
	}

	/**
	 * One kind as {@code background_status} shows it.
	 *
	 * <p>{@code recurring} is what stops a time reading as the time: a kind that fires four times
	 * an hour has a next firing, not a slot, and a deploy notice naming 19:45 for it invites the
	 * reader to expect one run.
	 */
	public record Line(String kind, boolean enabled, ZonedDateTime next, Outcome last,
			boolean recurring) {
	}

	/** A kind whose firing fell inside the window. */
	private record Due(Kind kind, ZonedDateTime firing, boolean modelBacked) {
	}

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

	/** The portfolio-brief template's notice when no research was supplied; it appears nowhere else. */
	static final String OMITTED_MARKER = "class=\"omitted\"";

	static final String MARKET_PROMPT = """
			This is a scheduled run; nobody is waiting for a reply.
			Produce today's daily market brief: fetch the `market-report` playbook with \
			playbook_get and follow it. Write the result with report_market.
			Do not call report_send and do not send the report anywhere — writing it is the whole \
			task. End with one line naming the file written.""";

	static final String PORTFOLIO_PROMPT = """
			This is a scheduled run; nobody is waiting for a reply.
			Produce today's portfolio brief with research: fetch the `portfolio-report` playbook \
			with playbook_get and follow it. Write the result with report_portfolio, passing the \
			research you gathered.
			Do not call report_send and do not send the report anywhere — writing it is the whole \
			task. End with one line naming the file written.""";

	/** Where US prices are quoted. A fact of the market, not a tunable. */
	private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

	private static final DateTimeFormatter STAMP =
			DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH);

	private final ReportTools reports;

	private final ReportArchiveService archive;

	private final CashFlowReportService cashFlow;

	private final EarningsReactionReportService reactions;

	/** The one kind that needs neither the report tools nor a model. */
	private final AlertJournalReportService alerts;

	/** As last synced, read at each use: the crons, the switches and whether the brief is researched. */
	private final Supplier<ScheduledReportsProperties> properties;

	private final boolean ticking;

	private final ChatProviderRegistryService providers;

	private final ChatAuditService audit;

	private final Supplier<SessionMode> sessionMode;

	private final Clock clock;

	private final ZoneId zone;

	/** Concurrent, and read without the tick's lock: status must not wait out a model run. */
	private final Map<Kind, Outcome> last = new ConcurrentHashMap<>();

	private ZonedDateTime lastChecked;

	/** Where each report's run is kept for the Jobs page; absent where no monitor is built. */
	private ObjectProvider<JobMonitorService> jobs;

	/** The report being generated, as a run of its own on the Jobs page; null between runs. */
	private JobMonitorService.InnerRun inner;

	/** The name the reports are described under on the Jobs page: the tick that runs them. */
	private static final String TICK_KEY = ReportScheduleService.class.getName() + ".tick";

	/** The reports in plain words, for the Jobs page. */
	private static final Map<Kind, String> NAMES = Map.of(Kind.PNL, "💹 P/L report",
			Kind.VOLUME, "📊 Volume report", Kind.PROJECTION, "🔮 Projection report",
			Kind.CASH_FLOW, "💸 Cash flow report", Kind.PORTFOLIO, "💼 Portfolio brief",
			Kind.MARKET, "🌍 Market brief", Kind.ALERTS, "🔔 Alerts report",
			Kind.EARNINGS_REACTION, "📈 Earnings reaction report");

	public void recordRunsWith(ObjectProvider<JobMonitorService> jobs) {
		this.jobs = jobs;
		describeJobs();
	}

	/**
	 * Tells the Jobs page each report's name, crons and switch. Pushed, at wiring and on each
	 * tick, so the page never calls in here. With the tick off no report runs, so each reads off.
	 */
	private void describeJobs() {
		if (Objects.isNull(this.jobs)) {
			return;
		}
		List<JobMonitorService.InnerJob> described = new ArrayList<>();
		for (Kind kind : Kind.values()) {
			List<String> crons = Objects.requireNonNullElse(crons(kind), List.<CronExpression>of())
					.stream().map(CronExpression::toString).toList();
			described.add(new JobMonitorService.InnerJob(JobMonitorService.REPORT_PREFIX + label(kind),
					NAMES.get(kind), crons, this.ticking && isEnabled(kind) && !crons.isEmpty()));
		}
		this.jobs.ifAvailable(monitor -> monitor.describeInnerJobs(TICK_KEY, described, this.zone));
	}

	public ReportScheduleService(ReportTools reports, CashFlowReportService cashFlow,
			EarningsReactionReportService reactions,
			ReportArchiveService archive, AlertJournalReportService alerts,
			Supplier<ScheduledReportsProperties> properties,
			ChatProviderRegistryService providers, ChatAuditService audit,
			Supplier<SessionMode> sessionMode, Clock clock, ZoneId zone) {
		this.reports = reports;
		this.cashFlow = cashFlow;
		this.reactions = reactions;
		this.archive = archive;
		this.alerts = alerts;
		this.properties = properties;
		this.providers = providers;
		this.audit = audit;
		this.sessionMode = sessionMode;
		this.clock = clock;
		this.zone = zone;
		this.lastChecked = ZonedDateTime.now(clock).withZoneSameInstant(zone);
		this.ticking = !Scheduled.CRON_DISABLED.equals(properties.get().tick());
		// At startup, naming the provider: found at the first model run it would be a failed brief.
		List<String> unmodelled = providers.names().stream()
				.filter(name -> Objects.isNull(properties.get().modelFor(name))).toList();
		if (!unmodelled.isEmpty()) {
			throw new IllegalStateException("agent.scheduled-reports.providers names no model for "
					+ String.join(", ", unmodelled) + "; every agent.chat.providers entry needs one");
		}
	}

	/**
	 * A kind's crons as last synced, enabled or not — status names both. Read at every use, so a
	 * changed time applies at the next tick; the bind has already refused one that does not parse.
	 */
	private List<CronExpression> crons(Kind kind) {
		ScheduledReportsProperties now = this.properties.get();
		List<String> crons = switch (kind) {
			case PNL -> now.pnl().cron();
			case VOLUME -> now.volume().cron();
			case PROJECTION -> now.projection().cron();
			case CASH_FLOW -> now.cashFlow().cron();
			case PORTFOLIO -> now.portfolio().cron();
			case MARKET -> now.market().cron();
			case ALERTS -> now.alerts().cron();
			case EARNINGS_REACTION -> now.earningsReaction().cron();
		};
		return Objects.isNull(crons) || crons.isEmpty() ? null
				: crons.stream().map(CronExpression::parse).toList();
	}

	@Scheduled(cron = "${agent.scheduled-reports.tick}")
	@SchedulerLock(name = "report-schedule-tick")
	public void tick() {
		try {
			runDue(ZonedDateTime.now(this.clock).withZoneSameInstant(this.zone));
		}
		catch (RuntimeException ex) {
			// A throwing scheduled task is never rescheduled; every later firing would be lost.
			log.error("Report schedule tick failed", ex);
		}
	}

	/** Generates every enabled kind whose firing fell after the previous tick, and returns them. */
	synchronized List<Kind> runDue(ZonedDateTime now) {
		describeJobs();
		List<Due> due = new ArrayList<>();
		for (Kind kind : Kind.values()) {
			if (!isEnabled(kind)) {
				continue;
			}
			latestFiring(crons(kind), this.lastChecked, now)
					.ifPresent(firing -> due.add(new Due(kind, firing, isModelBacked(kind))));
		}
		// The window's end is this tick's start: a firing that lands while the runs below take
		// their minutes belongs to the next tick's window, not to none.
		this.lastChecked = now;
		due.sort(Comparator.comparing(Due::modelBacked));

		List<Kind> ran = new ArrayList<>();
		for (Due each : due) {
			ran.add(each.kind());
			run(each);
		}
		return ran;
	}

	/** The last firing in {@code (after, until]}, or empty when none fell inside it. */
	static Optional<ZonedDateTime> latestFiring(CronExpression cron, ZonedDateTime after,
			ZonedDateTime until) {
		return latestFiring(List.of(cron), after, until);
	}

	static Optional<ZonedDateTime> latestFiring(List<CronExpression> crons, ZonedDateTime after,
			ZonedDateTime until) {
		ZonedDateTime found = null;
		ZonedDateTime next = next(crons, after);
		while (Objects.nonNull(next) && !next.isAfter(until)) {
			found = next;
			next = next(crons, next);
		}
		return Optional.ofNullable(found);
	}

	/** The earliest firing of any of the crons after {@code from}; null when there is none. */
	private static ZonedDateTime next(List<CronExpression> crons, ZonedDateTime from) {
		if (Objects.isNull(crons)) {
			return null;
		}
		return crons.stream().map(cron -> cron.next(from)).filter(Objects::nonNull)
				.min(Comparator.naturalOrder()).orElse(null);
	}

	private void run(Due due) {
		Kind kind = due.kind();
		this.inner = Objects.isNull(this.jobs) ? null : Optional.ofNullable(this.jobs.getIfAvailable())
				.map(monitor -> monitor.startInner(JobMonitorService.REPORT_PREFIX + label(kind))).orElse(null);
		try {
			if (writtenSince(kind, due.firing().toInstant())) {
				record(kind, "already written");
				return;
			}
			switch (kind) {
				case PNL -> {
					this.reports.buildPnlReport();
					record(kind, "generated");
				}
				case VOLUME -> {
					this.reports.buildVolumeReport();
					record(kind, "generated");
				}
				case PROJECTION -> runProjection();
				case CASH_FLOW -> {
					this.cashFlow.build();
					record(kind, "generated");
				}
				case PORTFOLIO -> runPortfolio();
				case MARKET -> runMarket();
				case ALERTS -> runAlerts();
				case EARNINGS_REACTION -> {
					this.reactions.build();
					record(kind, "generated");
				}
			}
		}
		catch (RuntimeException ex) {
			// One kind failing must not cost the kinds after it in the same tick.
			log.warn("Scheduled {} report failed: {}", label(kind), ex.getMessage());
			record(kind, JobMonitorService.Outcome.ERROR, "failed: " + reason(ex));
		}
		catch (VirtualMachineError error) {
			// Out of memory or stack: nothing after it can be trusted, so recorded and let go.
			record(kind, JobMonitorService.Outcome.ERROR, "failed: " + error.getClass().getSimpleName());
			throw error;
		}
		catch (Error error) {
			// A linkage or assertion failure in one report must not cost the reports after it.
			log.error("Scheduled {} report failed", label(kind), error);
			record(kind, JobMonitorService.Outcome.ERROR, "failed: " + error.getClass().getSimpleName());
		}
		finally {
			if (Objects.nonNull(this.inner)) {
				this.inner.finish(JobMonitorService.Outcome.WARN, "ended without an outcome");
				this.inner = null;
			}
		}
	}

	/**
	 * Always with no monthly contribution. A page written without the broker's total still lands,
	 * stating why, but the run is recorded as failed so status says so too.
	 */
	private void runProjection() {
		ReportTools.BuiltProjection built = this.reports.buildProjectionReport(null);
		if (Objects.isNull(built.unavailable())) {
			record(Kind.PROJECTION, "generated");
		}
		else {
			record(Kind.PROJECTION, JobMonitorService.Outcome.ERROR, "failed: " + built.unavailable());
		}
	}

	/** Spends no tokens and reads no portfolio, so it has no fallback: it writes or it throws. */
	private void runAlerts() {
		this.alerts.write();
		record(Kind.ALERTS, "generated");
	}

	private void runPortfolio() {
		if (!this.properties.get().portfolio().isResearched()) {
			this.reports.buildPortfolioReport(null);
			record(Kind.PORTFOLIO, "generated");
			return;
		}
		Optional<String> failure = modelRun(Kind.PORTFOLIO, withTime(PORTFOLIO_PROMPT));
		if (failure.isEmpty()) {
			// A file proves the brief was written, not that research went into it.
			record(Kind.PORTFOLIO, researchOmitted() ? JobMonitorService.Outcome.WARN : JobMonitorService.Outcome.OK, researchOmitted()
					? "generated without research: the model supplied none"
					: "generated with research");
			return;
		}
		// A brief without news is still the brief; no brief is a hole in the archive.
		log.warn("Scheduled portfolio research failed ({}); writing the brief without it",
				failure.get());
		this.reports.buildPortfolioReport(null);
		record(Kind.PORTFOLIO, JobMonitorService.Outcome.WARN, "fell back to no research: " + failure.get());
	}

	/**
	 * The prompt with the run's own clock in front. The CLI knows the date and not the hour, so
	 * a 16:30 run once wrote "before the US open" an hour into the US session and used Friday's
	 * closes.
	 */
	String withTime(String prompt) {
		ZonedDateTime now = ZonedDateTime.now(this.clock);
		return "It is " + STAMP.format(now.withZoneSameInstant(this.zone)) + " in Berlin, which is "
				+ STAMP.format(now.withZoneSameInstant(NEW_YORK)) + " in New York.\n" + prompt;
	}

	private void runMarket() {
		// No substitute: a market brief without research would be an empty page posing as one.
		Optional<String> failure = modelRun(Kind.MARKET, withTime(MARKET_PROMPT));
		if (failure.isPresent()) {
			log.warn("Scheduled market brief failed: {}", failure.get());
			record(Kind.MARKET, JobMonitorService.Outcome.ERROR, "failed: " + failure.get());
			return;
		}
		record(Kind.MARKET, "generated");
	}

	/**
	 * One fresh, one-shot answer from the reports' provider.
	 *
	 * <p>Success is the file on disk, not the model's word for it: a run that says it wrote the
	 * report and did not is exactly the failure worth catching.
	 *
	 * @return empty when the report was written, else why not
	 */
	private Optional<String> modelRun(Kind kind, String prompt) {
		String name = providerName();
		Optional<String> unavailable = this.providers.unavailableReason(name);
		if (unavailable.isPresent()) {
			return Optional.of("the " + name + " provider is unavailable: " + unavailable.get());
		}
		ChatProviderRegistryService.Provider provider = this.providers.find(name).orElseThrow();
		String model = this.properties.get().modelFor(name);
		if (Objects.isNull(model)) {
			return Optional.of("no report model for the " + name
					+ " provider under agent.scheduled-reports.providers");
		}

		Instant started = this.clock.instant();
		long startedNanos = System.nanoTime();
		String text = null;
		String error = null;
		String sessionId = null;
		boolean degraded = false;
		List<String> refusals = List.of();
		AnswerBackendService.Usage usage = AnswerBackendService.Usage.NONE;
		try {
			// Null resume id: a scheduled run must never continue, or pollute, the chat's own.
			AnswerBackendService.Answer answer = provider.backend().answer(prompt, null,
					new AnswerBackendService.Overrides(model, effort()));
			text = answer.text();
			usage = answer.usage();
			sessionId = answer.resumeId();
			degraded = answer.degraded();
			refusals = answer.refusals();
		}
		catch (BackendException ex) {
			error = ex.getMessage();
			refusals = ex.refusals();
		}
		catch (RuntimeException ex) {
			error = reason(ex);
		}
		if (!refusals.isEmpty()) {
			log.warn("Scheduled {} run was refused {}", label(kind), String.join(", ", refusals));
		}

		this.audit.record(new ChatAuditService.Entry(
				"scheduled-" + label(kind) + "-" + DAY.format(today()), true, null, prompt, text,
				mode(), error, sessionId, degraded,
				(System.nanoTime() - startedNanos) / 1_000_000, usage, refusals),
				new ChatAuditService.Attribution(provider.name(), model));

		if (writtenSince(kind, started)) {
			return Optional.empty();
		}
		if (Objects.nonNull(error)) {
			return Optional.of(error);
		}
		return Optional.of(refusals.isEmpty()
				? "the run ended without writing the report"
				: "the run ended without writing the report; refused " + String.join(", ", refusals));
	}

	/** The effort for reports, read at each run; null, only in tests, keeps the provider's own. */
	String effort() {
		ScheduledReportsProperties.Effort effort = this.properties.get().modelEffort();
		return Objects.isNull(effort) ? null : effort.flag();
	}

	/** The provider named for reports, read at each run; blank follows chat's default. */
	String providerName() {
		String configured = this.properties.get().modelProvider();
		return StringUtils.hasText(configured) ? configured.strip() : this.providers.defaultName();
	}

	/** Whether today's brief carries the template's research-omitted notice. */
	private boolean researchOmitted() {
		try {
			return Files.readString(file(Kind.PORTFOLIO)).contains(OMITTED_MARKER);
		}
		catch (IOException ex) {
			return false;
		}
	}

	private Path file(Kind kind) {
		return this.archive.pathFor(kind, today());
	}

	/** Whether today's file of this kind was written at or after {@code since}. */
	private boolean writtenSince(Kind kind, Instant since) {
		Path file = file(kind);
		try {
			return Files.isRegularFile(file)
					&& !Files.getLastModifiedTime(file).toInstant().isBefore(since);
		}
		catch (IOException ex) {
			return false;
		}
	}

	/** The Berlin date, which is the date the report tools name their files by. */
	private LocalDate today() {
		return LocalDate.now(this.clock.withZone(this.zone));
	}

	private String mode() {
		try {
			return this.sessionMode.get().label();
		}
		catch (RuntimeException ex) {
			return SessionMode.UNKNOWN.label();
		}
	}

	private void record(Kind kind, String text) {
		record(kind, JobMonitorService.Outcome.OK, text);
	}

	/** How the run ended, stated by the caller rather than read back out of the text. */
	private void record(Kind kind, JobMonitorService.Outcome outcome, String text) {
		log.info("Scheduled {} report: {}", label(kind), text);
		if (Objects.nonNull(this.inner)) {
			this.inner.finish(outcome, text);
			this.inner = null;
		}
		this.last.put(kind, new Outcome(ZonedDateTime.now(this.clock).withZoneSameInstant(this.zone),
				text));
	}

	private boolean isEnabled(Kind kind) {
		return switch (kind) {
			case PNL -> this.properties.get().pnl().isEnabled();
			case VOLUME -> this.properties.get().volume().isEnabled();
			case PROJECTION -> this.properties.get().projection().isEnabled();
			case CASH_FLOW -> this.properties.get().cashFlow().isEnabled();
			case PORTFOLIO -> this.properties.get().portfolio().isEnabled();
			case MARKET -> this.properties.get().market().isEnabled();
			case ALERTS -> this.properties.get().alerts().isEnabled();
			case EARNINGS_REACTION -> this.properties.get().earningsReaction().isEnabled();
		};
	}

	private boolean isModelBacked(Kind kind) {
		return switch (kind) {
			case PNL -> false;
			case VOLUME -> false;
			case PROJECTION -> false;
			case CASH_FLOW -> false;
			case PORTFOLIO -> this.properties.get().portfolio().isResearched();
			case MARKET -> true;
			case ALERTS -> false;
			case EARNINGS_REACTION -> false;
		};
	}

	static String label(Kind kind) {
		return kind.name().toLowerCase(Locale.ENGLISH);
	}

	private static String reason(RuntimeException ex) {
		return Objects.requireNonNullElse(ex.getMessage(), ex.getClass().getSimpleName());
	}

	/**
	 * Every kind, its next firing from {@code now}, and how its last run ended.
	 *
	 * <p>Not synchronized: a tick holds its lock through a model run of up to the answer timeout,
	 * and that run may itself ask for {@code background_status}.
	 */
	public List<Line> lines(ZonedDateTime now) {
		List<Line> lines = new ArrayList<>();
		for (Kind kind : Kind.values()) {
			List<CronExpression> crons = crons(kind);
			ZonedDateTime next = isEnabled(kind) ? next(crons, now) : null;
			lines.add(new Line(label(kind), isEnabled(kind), next, this.last.get(kind),
					firesAgainSameDay(crons, next)));
		}
		return lines;
	}

	/** Whether another firing follows within the day — a cadence rather than a daily slot. */
	private static boolean firesAgainSameDay(List<CronExpression> crons, ZonedDateTime next) {
		if (Objects.isNull(next)) {
			return false;
		}
		ZonedDateTime after = next(crons, next);
		return Objects.nonNull(after) && after.isBefore(next.plusDays(1));
	}

	/**
	 * Whether the tick has a timer at all; {@code "-"} keeps the bean and registers none. The value
	 * the timer was registered from, since a changed tick applies only at the next start.
	 */
	public boolean isTicking() {
		return this.ticking;
	}
}
