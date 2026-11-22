package capital.scalable.agent.schedule.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.time.format.DateTimeFormatter;
import java.time.ZonedDateTime;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.service.ChatBridgeStatusService;
import capital.scalable.agent.chat.service.PollerSupervisorService;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.model.PowerSource;
import capital.scalable.agent.platform.service.PowerSourceService;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.reminders.repository.ReminderRepository;
import capital.scalable.agent.reports.service.ReportArchiveService;

import org.springframework.beans.factory.ObjectProvider;
import java.util.Comparator;

/**
 * What each piece of background work is doing, in one place.
 *
 * <p>Read by the {@code background_status} tool and by the notice sent on deployment. Both
 * asking the same object is the point: a start-up message claiming a component is fine while the
 * tool reports it broken would make both untrustworthy, and the two were written a month apart.
 *
 * <p>Hand-wired rather than {@code @Service} (convention 7's derived-argument case): the report root
 * is a value {@link ReportArchiveService} computes, and injecting that service instead would drag its
 * {@code AgentProperties} into every test of a status string.
 */
@RequiredArgsConstructor
public class BackgroundStatusService {

	/**
	 * @param configured whether it has what it needs to work at all
	 * @param detail why it is in this state, so "off" is never ambiguous
	 */
	public record Component(String name, boolean enabled, boolean configured, String detail) {

		/** Working: switched on and holding what it needs. */
		public boolean isOperational() {
			return this.enabled && this.configured;
		}
	}

	private final ObjectProvider<PollerSupervisorService> supervisor;

	private final ObjectProvider<ChatBridgeStatusService> chatPoller;

	private final TelegramClient telegram;

	private final FinanceClient finance;

	private final ObjectProvider<EarningsScheduleService> earningsSchedule;

	private final Path reportRoot;

	private final boolean monitorEnabled;

	private final TradeNormaliserService trades;

	private final EarningsCalendarRepository calendar;

	private final Duration historySyncInterval;

	private final ObjectProvider<SessionModeDetectorService> modes;

	private final ObjectProvider<ScClient> client;

	private final ObjectProvider<ReminderScheduleService> reminderSchedule;

	private final ReminderRepository reminders;

	private final ObjectProvider<PowerScheduleService> powerSchedule;

	private final PowerSourceService powerSource;

	/** Null until set; unset, the schedule has no line at all. */
	private ObjectProvider<ReportScheduleService> reportSchedule;

	private Clock zonedClock;

	/** Null until set; unset, there is no settings line. */
	private ObjectProvider<SettingsService> settings;

	/**
	 * The report schedule's line, set after construction like the archive's journal: every test
	 * of the other lines would otherwise have to build a schedule it does not read.
	 */
	public void setReportSchedule(ObjectProvider<ReportScheduleService> schedule, Clock zoned) {
		this.reportSchedule = schedule;
		this.zonedClock = zoned;
	}

	/** The settings sync's line, set after construction for the same reason as the schedule's. */
	public void setSettings(ObjectProvider<SettingsService> settings) {
		this.settings = settings;
	}

	/**
	 * Whether the broker session can be read at all.
	 *
	 * <p>Asked because "switched on and wired up" is not the same as working. A monitor with a dead
	 * session is configured perfectly and cannot do a single thing, and reporting it operational is
	 * what let a deploy announce "all services operational" beside its own NOT LOGGED IN stamp.
	 *
	 * <p>Cheap: the detector behind this is cached for {@code agent.broker.session-mode-ttl}. A
	 * detector or client that is absent answers usable — this must never invent a fault.
	 */
	private SessionMode sessionMode() {
		SessionModeDetectorService detector = this.modes.getIfAvailable();
		ScClient sc = this.client.getIfAvailable();
		if (Objects.isNull(detector) || Objects.isNull(sc)) {
			return SessionMode.UNKNOWN;
		}
		try {
			return detector.detect(sc).session();
		}
		catch (RuntimeException ex) {
			// A status read must not fail because the status is bad.
			return SessionMode.UNKNOWN;
		}
	}

	public List<Component> components() {
		boolean earningsScheduled = Objects.nonNull(this.earningsSchedule.getIfAvailable());
		ChatBridgeStatusService poller = this.chatPoller.getIfAvailable();
		// Usability, not bean presence. The supervisor bean exists whether or not the bridge runs —
		// deliberately, so a caller can be told it is off — which meant asking "is the bean there"
		// answered yes on a machine with no token, no chat id, and chat switched off entirely.
		boolean chatRunning = Objects.nonNull(poller) && poller.isUsable();
		boolean caching = this.trades.caching();
		// Everything that reaches the account through `sc` is only as working as the session is.
		SessionMode session = sessionMode();
		boolean broker = session.usable();
		String sessionFault = "the broker session is " + session.label()
				+ ", so nothing can be read from the account until it is renewed";

		List<Component> components = new ArrayList<>(List.of(
				new Component("monitor", this.monitorEnabled, broker,
						!broker ? sessionFault
								: this.monitorEnabled
										? "runs on the configured interval during market hours"
										: "disabled by configuration; nothing else is affected"),
				new Component("earnings", earningsScheduled, this.finance.isAvailable(),
						earningsDetail(earningsScheduled)),
				new Component("reports", true, Files.isWritable(this.reportRoot),
						reportsDetail()),
				new Component("chat", chatRunning, this.telegram.isConfigured(),
						chatDetail(poller, chatRunning)),
				new Component("market-data", this.finance.isAvailable(), this.finance.isAvailable(),
						this.finance.isAvailable()
								// Says what is known and no more. A key that is set may still be
								// rejected or rate-limited, and nothing here has called anything —
								// "an API key is configured" invited the reader to hear "working".
								? "a key is set; whether it is accepted is not known until a request"
								: "no API key, so earnings and quotes are unavailable"),
				new Component("trade-history", true, caching && broker,
						broker ? tradeHistoryDetail(caching) : sessionFault),
				reminders(),
				earningsCoverage(),
				power()));
		SettingsService sync = Objects.isNull(this.settings) ? null
				: this.settings.getIfAvailable();
		if (Objects.nonNull(sync)) {
			components.add(settings(sync));
		}
		return List.copyOf(components);
	}

	/** One scheduled report as a phone reads it: a short label and its time, or "off". */
	public record ReportTime(String label, String time) {
	}

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

	/**
	 * When each report writes itself, earliest first, disabled ones last; empty when nothing is
	 * scheduled in this context. Times only — the weekday is in the cron, and a date is noise.
	 */
	public List<ReportTime> reportTimes() {
		ReportScheduleService schedule = Objects.isNull(this.reportSchedule) ? null
				: this.reportSchedule.getIfAvailable();
		if (Objects.isNull(schedule) || !schedule.isTicking()) {
			return List.of();
		}
		List<ReportScheduleService.Line> lines = new ArrayList<>(
				schedule.lines(ZonedDateTime.now(this.zonedClock)));
		lines.sort(Comparator.comparing((ReportScheduleService.Line line) ->
				Objects.isNull(line.next()) ? "99:99" : TIME.format(line.next())));
		return lines.stream().map(line -> new ReportTime(reportLabel(line.kind()), time(line)))
				.toList();
	}

	/** "next" where the kind fires again within the day, so a cadence does not read as a slot. */
	private static String time(ReportScheduleService.Line line) {
		if (Objects.isNull(line.next())) {
			return "off";
		}
		return (line.recurring() ? "next " : "") + TIME.format(line.next());
	}

	/** Ten characters at most, "projection"'s: a longer one wraps the deploy notice on a phone. */
	static String reportLabel(String kind) {
		return switch (kind) {
			case "portfolio" -> "brief";
			case "pnl" -> "P&L";
			case "cash_flow" -> "cash flow";
			case "earnings_reaction" -> "reaction";
			default -> kind;
		};
	}

	/** Scheduled runs that did not go to plan; a success is silent. */
	private List<String> reportProblems() {
		ReportScheduleService schedule = Objects.isNull(this.reportSchedule) ? null
				: this.reportSchedule.getIfAvailable();
		if (Objects.isNull(schedule)) {
			return List.of();
		}
		return schedule.lines(ZonedDateTime.now(this.zonedClock)).stream()
				.filter(line -> Objects.nonNull(line.last()))
				.filter(line -> line.last().text().startsWith("failed")
						|| line.last().text().startsWith("fell back")
						|| line.last().text().startsWith("generated without"))
				.map(line -> reportLabel(line.kind()) + " " + line.last().text())
				.toList();
	}

	/**
	 * The host's own power, which the watch can only report if the platform publishes one.
	 *
	 * <p>The reading is taken rather than assumed: this is the one component that can verify
	 * itself for the cost of two local file reads, and a watch running blind on a host with no
	 * power interface would otherwise report as working.
	 */
	private Component power() {
		if (Objects.isNull(this.powerSchedule.getIfAvailable())) {
			return new Component("power", false, true,
					"disabled by configuration; nothing else is affected");
		}
		PowerReading reading = this.powerSource.read();
		if (reading.source() == PowerSource.UNKNOWN) {
			return new Component("power", true, false,
					"this host publishes no power source, so losing main power cannot be seen");
		}
		String charge = Objects.isNull(reading.battery()) ? ""
				: ", at " + reading.battery() + "%";
		return new Component("power", true, true,
				reading.isOnMains() ? "on main power" + charge : "on battery" + charge);
	}

	/**
	 * Whether the last change found in the database was applied, and what waits for a restart.
	 *
	 * <p>A refused change leaves the agent on the values before it, which reads exactly like a
	 * change that worked unless something says otherwise.
	 */
	private Component settings(SettingsService sync) {
		var refusal = sync.refusal();
		if (refusal.isPresent()) {
			return new Component("settings", true, false,
					"a change in the database was refused and the previous values are in force; the "
							+ "next start will fail until it is fixed: " + refusal.get().reason());
		}
		var pending = sync.pendingRestart();
		return new Component("settings", true, true, pending.isEmpty()
				? "in step with the database"
				: "in step with the database; applies at the next start: "
						+ String.join(", ", pending));
	}

	/**
	 * What the user has asked to be told, and whether anything is still waiting to tell it.
	 *
	 * <p>Configured is not a dependency check here: reminders need nothing outside the agent's own
	 * database, so the only way this is not working is the ticker being switched off.
	 *
	 * <p>The pending count is the detail worth having. A reminder nobody can see is one the user
	 * cannot tell from a feature that quietly stopped.
	 */
	private Component reminders() {
		boolean scheduled = Objects.nonNull(this.reminderSchedule.getIfAvailable());
		if (!scheduled) {
			return new Component("reminders", false, true,
					"disabled by configuration; nothing recorded will be delivered");
		}
		long pending = this.reminders.pending().size();
		return new Component("reminders", true, true, pending == 0
				? "evaluated every tick; nothing is waiting"
				: "evaluated every tick; " + pending + " waiting to be delivered");
	}

	/**
	 * Whether the stored calendar covers every followed name, and which it does not.
	 *
	 * <p>Here because a coverage gap is invisible everywhere else: a refused symbol simply has no
	 * entries, which reads exactly like a name that is not reporting. Foxconn Interconnect sat
	 * uncovered that way until somebody went looking.
	 */
	private Component earningsCoverage() {
		return this.calendar.readRefresh()
				.map(refresh -> {
					// Four states, not two. Refused is actionable — a US-listed line usually
					// answers where a home-exchange one does not. Never-reports is a fund, where
					// there is nothing to act on and nothing missing.
					//
					// Unreachable is a timeout: the next sweep retries it, its stored rows stand.
					List<String> refused = refresh.failedSymbols();
					List<String> unreachable = refresh.unreachableSymbols();
					List<String> excluded = refresh.neverReport();
					StringBuilder detail = new StringBuilder();
					if (refused.isEmpty() && unreachable.isEmpty()) {
						detail.append("all ").append(refresh.symbolsSwept())
								.append(" swept symbol(s) answered");
					}
					if (!refused.isEmpty()) {
						detail.append(refused.size()).append(" of ").append(refresh.symbolsSwept())
								.append(" swept symbol(s) are refused by the provider, so no "
										+ "earnings are held for them: ")
								.append(String.join(", ", refused));
					}
					if (!unreachable.isEmpty()) {
						detail.append(detail.isEmpty() ? "" : "; ").append(unreachable.size())
								.append(" of ").append(refresh.symbolsSwept())
								.append(" could not be reached on the last sweep and are retried "
										+ "on the next, earlier dates kept: ")
								.append(String.join(", ", unreachable));
					}
					if (!excluded.isEmpty()) {
						detail.append("; ").append(excluded.size())
								.append(" excluded as never reporting: ")
								.append(String.join(", ", excluded));
					}
					return new Component("earnings-coverage", true,
							refused.isEmpty() && unreachable.isEmpty(),
							detail.toString());
				})
				.orElseGet(() -> new Component("earnings-coverage", true, false,
						"no sweep has completed, so nothing is known about coverage yet"));
	}

	/**
	 * A report reads only what this last wrote — see {@code TradeHistorySyncScheduleService}. Off
	 * is a real, supported mode, not a failure: {@code report_pnl} pages the broker itself
	 * instead, the same as before this schedule existed.
	 */
	private String tradeHistoryDetail(boolean caching) {
		return caching
				? "ticks every " + humanize(this.historySyncInterval) + " to keep the trade cache warm"
				: "history-cache is 0; caching is off, so the report pages the full history itself";
	}

	/**
	 * "PT1H" read by a person is "how long until this next fires" translated back into a unit they
	 * did not write — every value here comes from a config string like {@code "1h"} or {@code "5m"}
	 * to begin with, so this is that spelling, not a new one.
	 */
	private static String humanize(Duration duration) {
		long days = duration.toDays();
		if (days > 0 && duration.minusDays(days).isZero()) {
			return days + "d";
		}
		long hours = duration.toHours();
		if (hours > 0 && duration.minusHours(hours).isZero()) {
			return hours + "h";
		}
		long minutes = duration.toMinutes();
		if (minutes > 0 && duration.minusMinutes(minutes).isZero()) {
			return minutes + "m";
		}
		return duration.toSeconds() + "s";
	}

	/**
	 * Scheduled and keyed are separate failures.
	 *
	 * <p>A digest that fires on time against a calendar it cannot read sends "nothing today" every
	 * day, which is indistinguishable from a quiet week.
	 */
	private String earningsDetail(boolean scheduled) {
		if (!scheduled) {
			return "disabled by configuration; no digest is sent";
		}
		return this.finance.isAvailable()
				? "digest is scheduled and the calendar is readable"
				: "scheduled, but with no market-data key the calendar is always empty";
	}

	/**
	 * Writability, not existence.
	 *
	 * <p>The archive creates its directory on demand, so the failure worth reporting is a root that
	 * cannot be written — which surfaces as a report that renders and then cannot be found.
	 */
	private String reportsDetail() {
		if (!Files.isWritable(this.reportRoot)) {
			return this.reportRoot + " is not writable, so a rendered report has nowhere to land";
		}
		StringBuilder detail = new StringBuilder("writing to " + this.reportRoot);
		List<ReportTime> times = reportTimes();
		if (!times.isEmpty()) {
			detail.append(" · auto: ").append(String.join(", ", times.stream()
					.map(time -> time.label() + " " + time.time()).toList()));
		}
		reportProblems().forEach(problem -> detail.append(" · ").append(problem));
		return detail.toString();
	}

	/**
	 * Off with a reason, running but unproven, or running with evidence. The middle case matters:
	 * straight after a deploy no cycle has completed, and calling that healthy is a claim on nothing.
	 */
	private String chatDetail(ChatBridgeStatusService poller, boolean running) {
		if (!running) {
			return Objects.isNull(poller) ? "the poller is not wired into this context"
					: poller.unusableReason();
		}
		PollerSupervisorService health = this.supervisor.getIfAvailable();
		if (Objects.isNull(health)) {
			return "running" + providers(poller);
		}
		PollerSupervisorService.Health reading = health.health();
		if (!reading.isHealthy()) {
			return "%d consecutive failure(s): %s".formatted(reading.consecutiveFailures(),
					reading.lastError()) + providers(poller);
		}
		return (reading.cycles() == 0
				? "running; no poll cycle has completed yet"
				: "healthy after %d cycle(s)".formatted(reading.cycles())) + providers(poller);
	}

	/**
	 * Which providers can answer right now, and why the others cannot — a locked keyring or a
	 * missing sign-in shows here by name, never as a failed answer later.
	 */
	private static String providers(ChatBridgeStatusService poller) {
		Map<String, String> status = poller.providerStatus();
		if (status.isEmpty()) {
			return "";
		}
		StringBuilder detail = new StringBuilder("; providers: ");
		status.forEach((name, reason) -> detail.append(detail.length() > "; providers: ".length()
				? ", " : "").append(name).append(reason.isEmpty() ? " ready"
				: " unavailable — " + reason));
		return detail.toString();
	}
}
