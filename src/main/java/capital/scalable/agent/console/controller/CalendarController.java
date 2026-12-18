package capital.scalable.agent.console.controller;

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
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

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
			int held) {
	}

	/** One report as the day's list shows it; a figure is empty where none is stored. */
	public record Row(String isin, String name, String symbol, String tag, String tagClass, String when,
			String estimate, String actual, String currency, String result, String status) {
	}

	/** The reports of one day under its heading. */
	public record Day(String date, String label, List<Row> rows) {
	}

	private final HoldingsBrowserService holdings;

	private final ZoneId zone;

	private final Clock clock;

	public CalendarController(HoldingsBrowserService holdings, ZoneId localZone, Clock clock) {
		this.holdings = holdings;
		this.zone = localZone;
		this.clock = clock;
	}

	@GetMapping("/console/calendar")
	String calendar(@RequestParam(defaultValue = "") String month, @RequestParam(defaultValue = "") String day,
			Model model) {
		LocalDate today = LocalDate.now(this.clock.withZone(this.zone));
		YearMonth shown = monthOf(month, today);
		LocalDate first = shown.atDay(1);
		// Whole weeks, Monday first, so the grid is a rectangle and the edges show their neighbours.
		LocalDate from = first.with(DayOfWeek.MONDAY);
		LocalDate to = shown.atEndOfMonth().with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
		Map<LocalDate, List<Dated>> byDay = new TreeMap<>();
		this.holdings.reportsBetween(from, to).forEach(each -> byDay
				.computeIfAbsent(each.report().date(), ignored -> new ArrayList<>()).add(each));
		LocalDate selected = selectedDay(day, shown, today, byDay);

		List<List<Cell>> weeks = new ArrayList<>();
		for (LocalDate cursor = from; !cursor.isAfter(to); cursor = cursor.plusDays(7)) {
			List<Cell> week = new ArrayList<>();
			for (int i = 0; i < 7; i++) {
				LocalDate date = cursor.plusDays(i);
				List<Dated> reports = byDay.getOrDefault(date, List.of());
				week.add(new Cell(date.toString(), date.getDayOfMonth(), YearMonth.from(date).equals(shown),
						date.equals(today), date.equals(selected), reports.size(),
						(int) reports.stream().filter(each -> each.tag() == Tag.HOLDING).count()));
			}
			weeks.add(week);
		}
		List<Day> days = new ArrayList<>();
		int inMonth = 0;
		for (Map.Entry<LocalDate, List<Dated>> each : byDay.entrySet()) {
			if (!YearMonth.from(each.getKey()).equals(shown)) {
				continue;
			}
			inMonth += each.getValue().size();
			days.add(new Day(each.getKey().toString(), DAY.format(each.getKey()),
					each.getValue().stream().map(one -> row(one, today)).toList()));
		}
		// The selected day may be a neighbour's: it still needs a list to show.
		if (days.stream().noneMatch(each -> each.date().equals(selected.toString()))) {
			days.add(new Day(selected.toString(), DAY.format(selected),
					byDay.getOrDefault(selected, List.of()).stream().map(one -> row(one, today)).toList()));
		}
		model.addAttribute("monthLabel", MONTH.format(shown));
		model.addAttribute("previous", shown.minusMonths(1).toString());
		model.addAttribute("next", shown.plusMonths(1).toString());
		model.addAttribute("thisMonth", YearMonth.from(today).toString());
		model.addAttribute("onThisMonth", shown.equals(YearMonth.from(today)));
		model.addAttribute("canPrevious", shown.isAfter(YearMonth.from(today).minusYears(YEARS)));
		model.addAttribute("canNext", shown.isBefore(YearMonth.from(today).plusYears(YEARS)));
		model.addAttribute("weeks", weeks);
		model.addAttribute("days", days);
		model.addAttribute("selected", selected.toString());
		model.addAttribute("reportsInMonth", inMonth);
		model.addAttribute("daysInMonth", (int) days.stream().filter(each -> !each.rows().isEmpty()).count());
		return "console/calendar";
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
