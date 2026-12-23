package capital.scalable.agent.mcp;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.config.ReminderProperties;
import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.service.ReminderResolverService;
import capital.scalable.agent.reminders.service.ReminderService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Recording, listing and withdrawing the things the user asked to be told.
 *
 * <p>Writes only to the agent's own reminders. Nothing here reaches the broker, the command guard,
 * a threshold or any safety setting — a reminder is a message to the user and cannot become an
 * instruction to anything else.
 *
 * <p>The lead is the user's, not the provider's. The calendar stores a reporting <em>date</em> and
 * no time of day, so nothing here can tell a pre-market release from an after-close one; the person
 * who watched the last one can, and says so by choosing the lead.
 */
@RequiredArgsConstructor
@Service
public class ReminderTools {

	/** The two leads {@code agent.reminders} names, as a caller spells them. */
	private static final String MORNING_BEFORE = "morning-before";

	private static final String BEFORE_CLOSE = "before-close";

	private final ReminderService reminders;

	private final ReminderResolverService resolver;

	private final InstrumentRepository instruments;

	/** Read at each use, so changed reminder leads apply without a restart. */
	private final Supplier<ReminderProperties> settings;

	private final ZoneId localZone;

	/**
	 * @param dueOn the date this currently resolves to, or null when the calendar holds no forward
	 *     report — which means "cannot say yet", never "never"
	 * @param remaining how many deliveries are left, or null when unbounded
	 */
	public record ReminderView(String id, String isin, String name, String note, String anchor,
			String lead, LocalDate dueOn, int delivered, Integer remaining, String state,
			LocalDate lastDeliveredFor, LocalDate lastMissedFor) {
	}

	@McpTool(name = "reminder_create",
			description = "Record something to be told back to you before an instrument's next "
					+ "earnings report, or at a date you name. The note is delivered as written. "
					+ "Repeats at every future report unless you cap it with maxTimes. Does not "
					+ "trade, and does not change any threshold — it only sends you a message.")
	public ReminderView reminderCreate(
			@McpToolParam(description = "The instrument's ISIN, as portfolio_status reports it")
			String isin,

			@McpToolParam(description = "What to tell you, in your own words. Reproduced verbatim.")
			String note,

			@McpToolParam(description = "'morning-before' for the trading day before the report, "
					+ "or 'before-close' for the report's own day while a session is still open. "
					+ "Defaults to morning-before.", required = false)
			String lead,

			@McpToolParam(description = "How many times to send it. Leave empty to repeat at every "
					+ "future report until cancelled. 1 sends it once.", required = false)
			Integer maxTimes,

			@McpToolParam(description = "An exact date instead of an earnings anchor, as "
					+ "yyyy-MM-dd. A named date is delivered once and cannot repeat.",
					required = false)
			String onDate,

			@McpToolParam(description = "Time of day to send it, as HH:mm in the market-hours "
					+ "zone. Overrides the lead's own time while keeping which day it lands on.",
					required = false)
			String atTime,

			@McpToolParam(description = "How many TRADING days before the report to send it, "
					+ "overriding the lead's own. 0 is the report's own day. Use this when neither "
					+ "preset fits — a run-up you want to be ahead of, say.", required = false)
			Integer daysBefore) {

		if (StringUtils.hasText(onDate)) {
			// No lead is consulted here: a named date has no report to lead. Reading one would
			// reject an unrecognised lead on a reminder that never uses it, and silently inherit
			// morning-before's time when none was given.
			Instant at = namedDate(onDate).atTime(namedTime(atTime))
					.atZone(this.localZone).toInstant();
			return view(this.reminders.create(isin, note, AnchorKind.AT, at, null, null,
					Objects.isNull(maxTimes) ? 1 : maxTimes, "mcp"));
		}
		ReminderProperties.Lead chosen = leadOf(lead);
		if (Objects.nonNull(daysBefore) && daysBefore < 0) {
			throw new IllegalArgumentException(
					"daysBefore counts backwards from the report, so it is zero or more; got "
							+ daysBefore);
		}
		return view(this.reminders.create(isin, note, AnchorKind.BEFORE_EARNINGS, null,
				Objects.isNull(daysBefore) ? chosen.daysBefore() : daysBefore,
				timeOf(lead, atTime), maxTimes, "mcp"));
	}

	/**
	 * The lead's own time, or the one the caller named.
	 *
	 * <p>Separate from the lead so a time can be moved without also moving which day the reminder
	 * lands on — the two are independent choices and conflating them silently changes the other.
	 */
	private LocalTime timeOf(String lead, String atTime) {
		return StringUtils.hasText(atTime) ? namedTime(atTime) : leadOf(lead).at();
	}

	/** Midnight when unnamed: a dated reminder with no time is owed at the start of that day. */
	private static LocalTime namedTime(String atTime) {
		if (!StringUtils.hasText(atTime)) {
			return LocalTime.MIDNIGHT;
		}
		try {
			return LocalTime.parse(atTime);
		}
		catch (DateTimeParseException ex) {
			throw new IllegalArgumentException(
					"atTime is HH:mm in the market-hours zone; got '" + atTime + "'", ex);
		}
	}

	private static LocalDate namedDate(String onDate) {
		try {
			return LocalDate.parse(onDate);
		}
		catch (DateTimeParseException ex) {
			throw new IllegalArgumentException(
					"onDate is yyyy-MM-dd; got '" + onDate + "'", ex);
		}
	}

	@McpTool(name = "reminder_list",
			description = "Every reminder recorded, with the date its anchor currently resolves "
					+ "to, how many deliveries it has made against its limit, and whether it has "
					+ "ever missed its window. Includes spent and cancelled ones, so a reminder "
					+ "that stopped can be told apart from one that was never created.")
	public List<ReminderView> reminderList() {
		return this.reminders.all().stream().map(this::view).toList();
	}

	@McpTool(name = "reminder_stop",
			description = "Stop a reminder so it is never delivered again. The only thing that "
					+ "ends one set to repeat. Stopping one that has already fired prevents the "
					+ "next. Named 'stop' rather than 'cancel' because this agent's safety "
					+ "perimeter forbids a tool whose name carries an order verb.")
	public ReminderView reminderStop(
			@McpToolParam(description = "The reminder's id, as reminder_list reports it")
			String id) {
		return this.reminders.cancel(id, "agent").map(this::view).orElse(null);
	}

	/**
	 * Unknown spellings are refused rather than silently defaulted: a lead quietly turned into the
	 * wrong one produces a reminder that arrives at a time nobody chose.
	 */
	private ReminderProperties.Lead leadOf(String lead) {
		if (!StringUtils.hasText(lead) || MORNING_BEFORE.equalsIgnoreCase(lead)) {
			return this.settings.get().morningBefore();
		}
		if (BEFORE_CLOSE.equalsIgnoreCase(lead)) {
			return this.settings.get().beforeClose();
		}
		throw new IllegalArgumentException(
				"lead is '" + MORNING_BEFORE + "' or '" + BEFORE_CLOSE + "'; got '" + lead + "'");
	}

	private ReminderView view(ReminderEntity reminder) {
		Integer remaining = reminder.isUnbounded() ? null
				: Math.max(0, reminder.limit() - reminder.deliveries());
		return new ReminderView(reminder.id(), reminder.isin(),
				name(reminder.isin()), reminder.text(), reminder.anchor().name(),
				leadName(reminder), this.resolver.resolve(reminder).map(due -> due.event())
						.orElse(null),
				reminder.deliveries(), remaining, reminder.state().name(),
				reminder.lastFiredFor(), reminder.lastMissedFor());
	}

	private String leadName(ReminderEntity reminder) {
		if (reminder.anchor() == AnchorKind.AT) {
			return "on the date named";
		}
		int days = Objects.isNull(reminder.offsetDays()) ? 0 : reminder.offsetDays();
		return days == 0 ? "the report's own day at " + reminder.offsetTime()
				: days + " trading day(s) before, at " + reminder.offsetTime();
	}

	private String name(String isin) {
		return Objects.isNull(isin) ? null
				: this.instruments.find(isin).map(InstrumentEntity::name).orElse(null);
	}
}
