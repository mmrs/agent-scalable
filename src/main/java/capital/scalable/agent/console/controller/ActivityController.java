package capital.scalable.agent.console.controller;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RequestParam;

import capital.scalable.agent.activity.entity.ActivityEventEntity;
import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.repository.ActivityEventRepository;
import capital.scalable.agent.config.entity.SettingAuditEntity;
import capital.scalable.agent.config.repository.SettingAuditRepository;
import capital.scalable.agent.config.service.SettingsService;

/**
 * Everything that happened to the account, newest first: settings changes from
 * {@code settings_audit} and sign-in events from {@code activity_events}, read together. Read-only.
 */
@Controller
public class ActivityController {

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, dd.MM.yyyy",
			Locale.ENGLISH);

	/** Entries per page. */
	private static final int PAGE = 20;

	/** The last page reachable, so a hand-typed page number cannot ask for the whole history at once. */
	private static final int LAST_PAGE = 50;

	/** The filters the page offers, in order, with their labels. */
	static final Map<String, String> FILTERS = Map.of("all", "All", "settings", "⚙️ Settings",
			"sign-ins", "🔐 Sign-ins", "security", "🚨 Security", "agent", "🤖 Agent", "system",
			"🚀 System");

	private static final List<String> FILTER_ORDER = List.of("all", "settings", "sign-ins", "security",
			"agent", "system");

	/**
	 * One line of the history as the page shows it. A setting carries its old and new value; an
	 * event carries neither.
	 */
	public record Entry(Instant at, String time, String icon, String category, String title,
			String from, String to, String by) {

		public boolean setting() {
			return "settings".equals(this.category);
		}
	}

	/** The entries of one calendar day, under its heading. */
	public record Day(String label, List<Entry> entries) {
	}

	/** What the page draws, as {@code /console/api/activity} answers it. */
	public record ActivityData(List<Day> days, Map<String, Long> counts, String filter, List<Map<String,
			String>> filters, int page, int pages, List<Integer> pageNumbers, long total, int shownFrom, int shownTo,
			String zone) {
	}

	private final SettingAuditRepository settings;

	private final ActivityEventRepository events;

	private final ZoneId zone;

	private final Clock clock;

	public ActivityController(SettingAuditRepository settings, ActivityEventRepository events,
			ZoneId localZone, Clock clock) {
		this.settings = settings;
		this.events = events;
		this.zone = localZone;
		this.clock = clock;
	}

	/** The earlier address of the page, which is in the app now; its data is {@code /console/api/activity}. */
	@GetMapping("/console/activity")
	String page(HttpServletRequest request) {
		return AppController.moved(request, "activity");
	}

	@GetMapping("/console/api/activity")
	@ResponseBody
	ActivityData data(@RequestParam(defaultValue = "all") String filter,
			@RequestParam(defaultValue = "0") int page) {
		String shown = FILTERS.containsKey(filter) ? filter : "all";
		int at = Math.clamp(page, 0, LAST_PAGE);
		// Both sources are newest first, so the first (page + 1) pages of each hold this page's
		// entries whatever the mix; merged, sorted, and cut to the page.
		PageRequest upTo = PageRequest.of(0, (at + 1) * PAGE);
		List<Entry> merged = new ArrayList<>();
		long total = 0;
		if (shown.equals("all") || shown.equals("settings")) {
			Page<SettingAuditEntity> changes = this.settings.findAllByOrderByAtDesc(upTo);
			changes.forEach(row -> merged.add(setting(row)));
			total += changes.getTotalElements();
		}
		if (!shown.equals("settings")) {
			List<Kind> kinds = Arrays.stream(Kind.values())
					.filter(kind -> shown.equals("all") || kind.category().equals(shown)).toList();
			Page<ActivityEventEntity> happened = this.events.findByKindInOrderByAtDesc(kinds, upTo);
			happened.forEach(row -> merged.add(event(row)));
			total += happened.getTotalElements();
		}
		merged.sort(Comparator.comparing(Entry::at).reversed());
		// A page past the end, from a stale link or a changed filter, shows the last one instead.
		at = (int) Math.min(at, Math.max(0, (total - 1) / PAGE));
		int from = Math.min(at * PAGE, merged.size());
		List<Entry> shownEntries = merged.subList(from, Math.min(from + PAGE, merged.size()));
		int pages = (int) Math.min(LAST_PAGE + 1, Math.max(1, (total + PAGE - 1) / PAGE));
		return new ActivityData(days(shownEntries),
				counts(),
				shown,
				FILTER_ORDER.stream().map(key -> Map.of("key", key, "label", FILTERS.get(key))).toList(),
				at,
				pages,
				pageNumbers(at, pages),
				total,
				shownEntries.isEmpty() ? 0 : at * PAGE + 1,
				at * PAGE + shownEntries.size(),
				this.zone.getId());
	}

	/**
	 * The page buttons to show: the first, the last, and two either side of this one, with -1 for
	 * each gap, so a long history stays one row on a phone.
	 */
	static List<Integer> pageNumbers(int at, int pages) {
		List<Integer> numbers = new ArrayList<>();
		for (int page = 0; page < pages; page++) {
			if (page == 0 || page == pages - 1 || Math.abs(page - at) <= 2) {
				if (!numbers.isEmpty() && numbers.getLast() >= 0 && page - numbers.getLast() > 1) {
					numbers.add(-1);
				}
				numbers.add(page);
			}
		}
		return numbers;
	}

	/** Consecutive entries grouped by their day in the local zone, named Today and Yesterday. */
	private List<Day> days(List<Entry> entries) {
		LocalDate today = LocalDate.now(this.clock.withZone(this.zone));
		Map<LocalDate, List<Entry>> byDay = new LinkedHashMap<>();
		entries.forEach(entry -> byDay.computeIfAbsent(entry.at().atZone(this.zone).toLocalDate(),
				ignored -> new ArrayList<>()).add(entry));
		return byDay.entrySet().stream().map(day -> new Day(
				day.getKey().equals(today) ? "Today"
						: day.getKey().equals(today.minusDays(1)) ? "Yesterday" : DAY.format(day.getKey()),
				day.getValue())).toList();
	}

	/** How many entries each filter holds, for the counts on its chip. */
	private Map<String, Long> counts() {
		Map<String, Long> counts = new LinkedHashMap<>();
		counts.put("settings", this.settings.count());
		for (Kind kind : Kind.values()) {
			counts.merge(kind.category(), this.events.countByKind(kind), Long::sum);
		}
		counts.put("all", counts.values().stream().mapToLong(Long::longValue).sum());
		return counts;
	}

	private Entry setting(SettingAuditEntity row) {
		String by = "console".equals(row.source()) ? "you · console"
				: "sync".equals(row.source()) ? "database · sync" : row.source();
		return new Entry(row.at(), TIME.format(row.at().atZone(this.zone)), "⚙️", "settings", row.key(),
				SettingsService.display(row.oldValue()), SettingsService.display(row.newValue()), by);
	}

	private Entry event(ActivityEventEntity row) {
		return new Entry(row.at(), TIME.format(row.at().atZone(this.zone)), row.kind().icon(),
				row.kind().category(), row.summary(), "", "", row.by());
	}
}
