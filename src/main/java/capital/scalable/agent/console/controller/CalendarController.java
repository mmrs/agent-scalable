package capital.scalable.agent.console.controller;

import java.util.stream.Stream;
import java.time.LocalTime;
import java.time.Instant;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.util.StringUtils;
import capital.scalable.agent.reminders.service.ReminderService;
import capital.scalable.agent.reminders.model.ReminderState;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import capital.scalable.agent.holdings.model.FollowedInstrument.Tag;
import capital.scalable.agent.holdings.model.ReportDate;
import capital.scalable.agent.holdings.service.HoldingsBrowserService;
import capital.scalable.agent.holdings.service.HoldingsBrowserService.Dated;

/**
 * A month of earnings report dates as a calendar, with the chosen day's reports beside it.
 * Read-only, from the stored earnings calendar alone.
 */
@Controller
public class CalendarController {

	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy", Locale.ENGLISH);

	/** How far from the current month a hand-typed link may reach. */
	private static final int YEARS = 5;

	/** One cell of the month grid; a day outside the month is shown dimmed and not counted. */
	public record Cell(String date, int number, boolean inMonth, boolean today, boolean selected, int reports,
			int held, int reminders) {
	}

	/** One report as the day's list shows it; a figure is empty where none is stored. */
	public record Row(String isin, String name, String symbol, String tag, String tagClass, String when,
			String estimate, String actual, String currency, String result, String status) {
	}

	/** One reminder as the day's list shows it. */
	public record Note(String id, String text, String name, String when, String state, boolean stoppable) {
	}

	/** The reports and reminders of one day under its heading. */
	public record Day(String date, String label, List<Row> rows, List<Note> notes) {
	}

	private final HoldingsBrowserService holdings;

	private final ReminderService reminders;

	private final ZoneId zone;

	private final Clock clock;

	public CalendarController(HoldingsBrowserService holdings, ReminderService reminders, ZoneId localZone,
			Clock clock) {
		this.holdings = holdings;
		this.reminders = reminders;
		this.zone = localZone;
		this.clock = clock;
	}

	/** The earlier address of the page, which is in the app now; its data is {@code /console/api/calendar}. */
	@GetMapping("/console/calendar")
	String page(HttpServletRequest request) {
		return AppController.moved(request, "calendar");
	}

	/** One month as {@code /console/api/calendar} answers it: its grid, and each day that has something. */
	public record CalendarData(String month, String label, String previous, String next, String thisMonth,
			boolean canPrevious, boolean canNext, List<List<Cell>> weeks, List<Day> days, String selected,
			int reportsInMonth, int daysInMonth) {
	}

	@GetMapping("/console/api/calendar")
	@ResponseBody
	CalendarData data(@RequestParam(defaultValue = "") String month, @RequestParam(defaultValue = "") String day) {
		LocalDate today = LocalDate.now(this.clock.withZone(this.zone));
		YearMonth shown = monthOf(month, today);
		LocalDate first = shown.atDay(1);
		// Whole weeks, Monday first, so the grid is a rectangle and the edges show their neighbours.
		LocalDate from = first.with(DayOfWeek.MONDAY);
		LocalDate to = shown.atEndOfMonth().with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
		Map<LocalDate, List<Dated>> byDay = new TreeMap<>();
		this.holdings.reportsBetween(from, to).forEach(each -> byDay
				.computeIfAbsent(each.report().date(), ignored -> new ArrayList<>()).add(each));
		Map<LocalDate, List<ReminderEntity>> notesByDay = remindersBetween(from, to);
		Map<LocalDate, List<Dated>> busy = new TreeMap<>(byDay);
		notesByDay.keySet().forEach(date -> busy.computeIfAbsent(date, ignored -> new ArrayList<>()));
		LocalDate selected = selectedDay(day, shown, today, busy);

		List<List<Cell>> weeks = new ArrayList<>();
		for (LocalDate cursor = from; !cursor.isAfter(to); cursor = cursor.plusDays(7)) {
			List<Cell> week = new ArrayList<>();
			for (int i = 0; i < 7; i++) {
				LocalDate date = cursor.plusDays(i);
				List<Dated> reports = byDay.getOrDefault(date, List.of());
				week.add(new Cell(date.toString(), date.getDayOfMonth(), YearMonth.from(date).equals(shown),
						date.equals(today), date.equals(selected), reports.size(),
						(int) reports.stream().filter(each -> each.tag() == Tag.HOLDING).count(),
						notesByDay.getOrDefault(date, List.of()).size()));
			}
			weeks.add(week);
		}
		List<Day> days = new ArrayList<>();
		int inMonth = 0;
		for (Map.Entry<LocalDate, List<Dated>> each : busy.entrySet()) {
			if (!YearMonth.from(each.getKey()).equals(shown)) {
				continue;
			}
			inMonth += each.getValue().size();
			days.add(new Day(each.getKey().toString(), DAY.format(each.getKey()),
					each.getValue().stream().map(one -> row(one, today)).toList(),
					notes(each.getKey(), notesByDay.get(each.getKey()))));
		}
		// The selected day may be a neighbour's: it still needs a list to show.
		if (days.stream().noneMatch(each -> each.date().equals(selected.toString()))) {
			days.add(new Day(selected.toString(), DAY.format(selected),
					byDay.getOrDefault(selected, List.of()).stream().map(one -> row(one, today)).toList(),
					notes(selected, notesByDay.get(selected))));
		}
		return new CalendarData(shown.toString(), MONTH.format(shown), shown.minusMonths(1).toString(),
				shown.plusMonths(1).toString(), YearMonth.from(today).toString(),
				shown.isAfter(YearMonth.from(today).minusYears(YEARS)),
				shown.isBefore(YearMonth.from(today).plusYears(YEARS)), weeks, days, selected.toString(), inMonth,
				(int) days.stream().filter(each -> !each.rows().isEmpty() || !each.notes().isEmpty()).count());
	}

	/** Reminders by the day they fall on: an instant's own date, or the report date an anchor points at. */
	private Map<LocalDate, List<ReminderEntity>> remindersBetween(LocalDate from, LocalDate to) {
		Map<LocalDate, List<ReminderEntity>> byDay = new TreeMap<>();
		for (ReminderEntity each : this.reminders.all()) {
			// It stands on the report it was sent or missed for, and on the next only while one is owed.
			Stream<LocalDate> dates = each.anchor() == AnchorKind.AT && Objects.nonNull(each.at())
					? Stream.of(each.at().atZone(this.zone).toLocalDate())
					: Stream.of(each.state() == ReminderState.PENDING
							? this.reminders.resolvedEvent(each).orElse(null) : null, each.lastFiredFor(), each.lastMissedFor());
			dates.filter(date -> Objects.nonNull(date) && !date.isBefore(from) && !date.isAfter(to)).distinct()
					.forEach(date -> byDay.computeIfAbsent(date, ignored -> new ArrayList<>()).add(each));
		}
		return byDay;
	}

	private List<Note> notes(LocalDate day, List<ReminderEntity> found) {
		if (Objects.isNull(found)) {
			return List.of();
		}
		return found.stream().map(each -> new Note(each.id(), each.text(),
				Objects.requireNonNullElse(each.isin(), ""),
				each.anchor() == AnchorKind.AT ? each.at().atZone(this.zone).toLocalTime().withSecond(0)
						.withNano(0).toString() : each.offsetTime() + ", " + each.offsetDays()
						+ " trading day(s) before the report",
				standing(each, day), each.state() == ReminderState.PENDING)).toList();
	}

	/** What became of a reminder for that day; a repeating one is settled per report, not for good. */
	static String standing(ReminderEntity reminder, LocalDate event) {
		if (event.equals(reminder.lastFiredFor())) {
			return "Sent";
		}
		if (event.equals(reminder.lastMissedFor())) {
			return "Missed";
		}
		return switch (reminder.state()) {
			case PENDING -> "Will remind you";
			case SPENT -> reminder.deliveries() == 0 ? "Missed" : "Sent";
			case CANCELLED -> "Stopped";
		};
	}

	/** Adds a reminder for a day and time, from the console; chat adds earnings-anchored ones. */
	@PostMapping("/console/calendar/reminder")
	@ResponseBody
	Answer addReminder(@RequestParam String date, @RequestParam(defaultValue = "09:00") String time,
			@RequestParam String text, @RequestParam(defaultValue = "") String isin) {
		Instant at;
		try {
			at = LocalDate.parse(date.strip()).atTime(LocalTime.parse(time.strip())).atZone(this.zone).toInstant();
		}
		catch (DateTimeParseException ex) {
			return Answer.refused("That is not a day and a time. Nothing was added.");
		}
		try {
			this.reminders.create(StringUtils.hasText(isin) ? isin.strip() : null, text.strip(), AnchorKind.AT, at,
					null, null, 1, "console");
		}
		catch (IllegalArgumentException ex) {
			return Answer.refused("Nothing was added: " + ex.getMessage() + ".");
		}
		return Answer.done("Reminder added.");
	}

	/** Stops a reminder, whatever it was set by. */
	@PostMapping("/console/calendar/reminder/stop")
	@ResponseBody
	Answer stopReminder(@RequestParam String id) {
		return this.reminders.cancel(id, "you").map(stopped -> Answer.done("Reminder stopped."))
				.orElseGet(() -> Answer.refused("That reminder no longer exists."));
	}

	/** The month asked for, or this one when none or a malformed or far-off one was. */
	static YearMonth monthOf(String month, LocalDate today) {
		YearMonth current = YearMonth.from(today);
		try {
			YearMonth asked = month.isBlank() ? current : YearMonth.parse(month.strip());
			return asked.isBefore(current.minusYears(YEARS)) || asked.isAfter(current.plusYears(YEARS)) ? current : asked;
		}
		catch (DateTimeParseException ignored) {
			return current;
		}
	}

	/**
	 * The day to open on: the one asked for if it is in the shown month, else today when it is in
	 * it, else the first day with a report, else the first of the month.
	 */
	static LocalDate selectedDay(String day, YearMonth shown, LocalDate today, Map<LocalDate, List<Dated>> byDay) {
		try {
			LocalDate asked = LocalDate.parse(day.strip());
			if (YearMonth.from(asked).equals(shown)) {
				return asked;
			}
		}
		catch (DateTimeParseException ignored) {
			// fall through to the default
		}
		if (YearMonth.from(today).equals(shown)) {
			return today;
		}
		return byDay.keySet().stream().filter(date -> YearMonth.from(date).equals(shown)).findFirst()
				.orElse(shown.atDay(1));
	}

	private static Row row(Dated each, LocalDate today) {
		ReportDate date = each.report();
		String when = switch (date.time()) {
			case BEFORE_OPEN -> "before the open";
			case DURING_MARKET -> "during the session";
			case AFTER_CLOSE -> "after the close";
			case UNKNOWN -> "";
		};
		String result = "";
		if (Objects.nonNull(date.epsEstimate()) && Objects.nonNull(date.epsActual())) {
			int against = date.epsActual().compareTo(date.epsEstimate());
			result = against > 0 ? "up" : against < 0 ? "down" : "";
		}
		return new Row(Objects.requireNonNullElse(each.isin(), ""), each.name(),
				Objects.requireNonNullElse(each.symbol(), ""),
				Objects.isNull(each.tag()) ? "" : each.tag().label(),
				Objects.isNull(each.tag()) ? "" : each.tag().name().toLowerCase(Locale.ROOT), when,
				plain(date.epsEstimate()), plain(date.epsActual()),
				Objects.requireNonNullElse(date.epsCurrency(), ""), result,
				date.reported() ? "Reported" : date.date().isBefore(today) ? "No actual figure stored" : "Scheduled");
	}

	/** A figure as stored, trailing zeros trimmed but never fewer than two decimals; empty when absent. */
	private static String plain(BigDecimal value) {
		if (Objects.isNull(value)) {
			return "";
		}
		BigDecimal trimmed = value.stripTrailingZeros();
		return (trimmed.scale() < 2 ? trimmed.setScale(2) : trimmed).toPlainString();
	}
}
