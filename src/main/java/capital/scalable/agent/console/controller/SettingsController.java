package capital.scalable.agent.console.controller;

import org.springframework.util.StringUtils;
import org.springframework.util.MultiValueMap;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.config.SettingsCatalogue;
import capital.scalable.agent.config.SettingsStore;
import capital.scalable.agent.config.repository.SettingAuditRepository;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.config.service.SettingsService.RefusedChangeException;
import capital.scalable.agent.chat.service.ChatProviderSwitchService;
import capital.scalable.agent.console.service.ChatProviderRequestService;
import capital.scalable.agent.console.service.RestartRequestService;
import capital.scalable.agent.console.service.TelegramCodeHold.RefusedException;
import capital.scalable.agent.console.service.SettingChangeService;
import org.springframework.data.domain.PageRequest;
import java.util.stream.Collectors;
import java.util.regex.Pattern;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.Arrays;
import java.time.LocalTime;
import java.math.BigDecimal;

/**
 * The running configuration, and the one place besides mongosh that changes it.
 *
 * <p>Every value shown is the sync engine's snapshot or the seed. A change waits for a Telegram
 * code, then goes to the database; the page never writes memory.
 */
@Controller
@Slf4j
public class SettingsController {

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm",
			Locale.ROOT);

	/** One setting as the page shows it, with the control that edits it. */
	public record Row(String key, String name, String label, String description, String value,
			String fallback, boolean changed, boolean live, boolean pending, String running,
			String heldBy, Widget widget) {

		/** The part of its section a nested key belongs to — {@code calendar} — or "" for the whole. */
		public String part() {
			String[] segments = this.name.split("\\.");
			return segments.length > 2 ? segments[1] : "";
		}

		/** The first sentence, shown before the rest is opened. */
		@JsonProperty
		public String summary() {
			return SettingsController.summary(this.description);
		}
	}

	/** One part of a section under its own small heading; a null title shows none. */
	public record Part(String title, List<Row> rows) {
	}

	/** A group of settings under one heading, with what in it needs attention. */
	public record Section(String id, String title, String icon, String description,
			@JsonIgnore List<Row> rows) {

		/**
		 * The rows in their parts, in order. A section with no nested keys is one untitled part;
		 * otherwise its section-wide settings come first under their own title, so a part's
		 * settings never read as the section's, nor one part's as the next one's.
		 */
		@JsonProperty
		public List<Part> parts() {
			boolean nested = this.rows.stream().anyMatch(row -> !row.part().isEmpty());
			List<Part> parts = new ArrayList<>();
			String current = null;
			List<Row> members = new ArrayList<>();
			for (Row row : this.rows) {
				if (!row.part().equals(current)) {
					if (Objects.nonNull(current)) {
						parts.add(new Part(partTitle(this.id, current, nested), List.copyOf(members)));
					}
					current = row.part();
					members = new ArrayList<>();
				}
				members.add(row);
			}
			if (Objects.nonNull(current)) {
				parts.add(new Part(partTitle(this.id, current, nested), List.copyOf(members)));
			}
			return List.copyOf(parts);
		}

		@JsonProperty
		public long changed() {
			return this.rows.stream().filter(Row::changed).count();
		}

		@JsonProperty
		public long pending() {
			return this.rows.stream().filter(Row::pending).count();
		}

		@JsonProperty
		public long live() {
			return this.rows.stream().filter(Row::live).count();
		}
	}

	/** A heading over several sections, so related settings sit together. */
	public record Group(String title, String icon, List<Section> sections) {
	}

	/** The section of who answers in Telegram, which is no key of the settings collection. */
	private static final String CHAT = "chat";

	/** The row of it, as the page asks for a switch and shows the one waiting. */
	private static final String CHAT_PROVIDER = "chat-provider";

	/**
	 * Which group each section belongs to, in page order; anything unnamed goes to System. What
	 * fires an alert apart from where it goes, the market data apart from the account.
	 */
	private static final List<Map.Entry<String, List<String>>> GROUPS = List.of(
			Map.entry("🔔 Alerts", List.of("verdict", "watch", "pnl-notice", "power")),
			Map.entry("💬 Telegram & notifications", List.of(CHAT, "alerts")),
			Map.entry("📅 Earnings & reminders", List.of("earnings", "reminders")),
			Map.entry("📊 Research", List.of("research")),
			Map.entry("📥 Broker data", List.of("ingest")),
			Map.entry("💹 Market data", List.of("monitor", "market-hours")),
			Map.entry("📈 Account", List.of("projection")));

	/** A friendlier name where the key's own reads like code. */
	private static final Map<String, String> TITLES = Map.ofEntries(
			Map.entry("alerts", "Notification channels"), Map.entry("verdict", "Sell & buy lines"),
			Map.entry("watch", "Watchlist moves"), Map.entry("pnl-notice", "Daily P/L notice"),
			Map.entry("power", "Power warning"),
			Map.entry("research", "Research briefs"), Map.entry("ingest", "Broker ingest"),
			Map.entry("market-hours", "Market hours"));

	/** The title over a section's own settings where it also has parts; else "General". */
	private static final Map<String, String> SECTION_WIDE = Map.of(
			"research", "All briefs", "earnings", "Digest", "verdict", "Lines",
			"broker", "Connection");

	/** A part's title where its key would read like code, by section and part. */
	private static final Map<String, String> PART_TITLES = Map.ofEntries(
			Map.entry("research.market", "Market brief"),
			Map.entry("research.portfolio", "Portfolio brief"),
			Map.entry("ingest.snapshot", "Holdings, watchlist and cash"),
			Map.entry("ingest.transactions", "Trades, cash movements and income"),
			Map.entry("ingest.session", "Session mode"),
			Map.entry("verdict.realert", "Re-alert"),
			Map.entry("broker.session-expiry", "Sign-in expiry"));

	/**
	 * Where a key is shown, by its name without {@code agent.}: a report's file name and its
	 * measuring settings beside its switch and schedule, the files' common settings with the
	 * reports'. Only the page moves; the key and its stored value are untouched.
	 */
	static String shownAs(String name) {
		if (name.startsWith("reports.")) {
			String leaf = name.substring("reports.".length());
			return "research." + switch (leaf) {
				case "max-news-per-instrument" -> "portfolio." + leaf;
				default -> leaf;
			};
		}
		if (name.equals("prices.change-windows") || name.equals("prices.default-columns")) {
			return "research." + name.substring("prices.".length());
		}
		if (name.startsWith("earnings.reaction.") && !name.endsWith(".digest-windows")) {
			return "research.earnings-reaction." + name.substring("earnings.reaction.".length());
		}
		return name;
	}

	/** A nested key's name below its part's heading: {@code calendar.sweep} reads "Sweep". */
	static String withinPart(String leaf) {
		return leaf.contains(".") ? leaf.substring(leaf.indexOf('.') + 1) : leaf;
	}

	static String partTitle(String section, String part, boolean nested) {
		if (!nested) {
			return null;
		}
		if (part.isEmpty()) {
			return SECTION_WIDE.getOrDefault(section, "General");
		}
		return PART_TITLES.getOrDefault(section + "." + part, title(part));
	}

	/** A row's name where the key's leaf would read like code. */
	private static final Map<String, String> LABELS = Map.of(
			"agent.alerts.telegram-kinds", "Telegram",
			"agent.alerts.browser-kinds", "Browser notifications",
			"agent.alerts.desktop-kinds", "Desktop banners");

	/** Enum values a key's binding refuses, kept off its control so none can be picked. */
	private static final Map<String, Set<String>> REFUSED = Map.of(
			"agent.pnl-notice.running", Set.of("DAY"),
			"agent.pnl-notice.closes", Set.of("DAY"));

	/** A face for each section; anything unnamed gets the gear. */
	private static final Map<String, String> ICONS = Map.ofEntries(
			Map.entry("alerts", "📣"), Map.entry("watch", "👀"), Map.entry("verdict", "⚖️"),
			Map.entry("monitor", "📡"), Map.entry("earnings", "📅"),
			Map.entry("projection", "📈"), Map.entry("reports", "📄"),
			Map.entry("research", "🗓️"), Map.entry("ingest", "📥"), Map.entry("reminders", "⏰"),
			Map.entry("pnl-notice", "💰"), Map.entry("power", "🔌"), Map.entry("broker", "🏦"),
			Map.entry("market-hours", "🕘"), Map.entry("usage", "📊"));

	/** Up to the first full stop that ends a sentence; the whole text when there is none. */
	static String summary(String text) {
		if (Objects.isNull(text) || text.isBlank()) {
			return "";
		}
		var end = Pattern.compile("[.!?](\\s|$)").matcher(text);
		return end.find() ? text.substring(0, end.start() + 1) : text;
	}

	/**
	 * A section's on/off switch first, then what applies to the whole section, then each part's
	 * own, each in key order: the reports' model provider listed among the market brief's keys
	 * read as the market brief's alone.
	 */
	static List<Row> switchFirst(List<Row> rows) {
		return rows.stream().sorted(Comparator.comparingInt(SettingsController::rank)
				.thenComparing(Row::part)
				.thenComparing(row -> !row.name().endsWith(".enabled"))).toList();
	}

	private static int rank(Row row) {
		boolean sectionWide = row.name().chars().filter(c -> c == '.').count() <= 1;
		if (!sectionWide) {
			return 2;
		}
		return row.name().endsWith(".enabled") ? 0 : 1;
	}

	/** The sections under their headings, in the order the headings are listed; the rest last. */
	static List<Group> groups(List<Section> sections) {
		Map<String, Section> byId = new LinkedHashMap<>();
		sections.forEach(section -> byId.put(section.id(), section));
		List<Group> groups = new ArrayList<>();
		for (var group : GROUPS) {
			List<Section> members = group.getValue().stream().map(byId::remove)
					.filter(Objects::nonNull).toList();
			if (!members.isEmpty()) {
				String[] parts = group.getKey().split(" ", 2);
				groups.add(new Group(parts[1], parts[0], members));
			}
		}
		if (!byId.isEmpty()) {
			groups.add(new Group("System", "⚙️", List.copyOf(byId.values())));
		}
		return groups;
	}

	/** {@code scheduled-reports} reads as "Scheduled reports"; {@code pnl-notice} as "P/L notice". */
	static String title(String words) {
		String spaced = words.replace("pnl", "P/L").replace('-', ' ').replace(".", " › ");
		return Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
	}

	/**
	 * How a value is edited: a choice where the values are known, a stepper for numbers, an amount
	 * and a unit for a duration, free text only where nothing narrower fits.
	 *
	 * @param kind {@code bool}, {@code choice}, {@code choices}, {@code int}, {@code decimal},
	 *     {@code duration}, {@code time}, {@code list} or {@code text}
	 * @param step the stepper's increment, and {@code places} the decimals it keeps
	 * @param items a list's entries, one field each, edited as {@code itemKind}
	 */
	public record Widget(String kind, List<String> options, Set<String> selected, String amount,
			String unit, String step, int places, List<String> items, String itemKind) {

		Widget(String kind, List<String> options, Set<String> selected, String amount, String unit,
				String step, int places) {
			this(kind, options, selected, amount, unit, step, places, List.of(), "");
		}

		static Widget of(String kind) {
			return new Widget(kind, List.of(), Set.of(), "", "", "1", 0);
		}
	}

	private static final Pattern DURATION =
			Pattern.compile("^(\\d+)(ms|s|m|h|d)$");

	private static final Pattern TIME =
			Pattern.compile("^\\d{2}:\\d{2}$");

	private static final List<String> UNITS = List.of("ms", "s", "m", "h", "d");

	/** The control for a key, from the type it binds to where a record names it, else its value. */
	/** The control for a key, without the values its binding refuses. */
	static Widget widget(String key, Optional<Type> type, Object value) {
		Widget widget = widget(type, value);
		Set<String> refused = REFUSED.getOrDefault(key, Set.of());
		return refused.isEmpty() ? widget : new Widget(widget.kind(),
				widget.options().stream().filter(option -> !refused.contains(option)).toList(),
				widget.selected(), widget.amount(), widget.unit(), widget.step(), widget.places(),
				widget.items(), widget.itemKind());
	}

	static Widget widget(Optional<Type> type, Object value) {
		Class<?> element = type.flatMap(SettingsController::listElement).orElse(null);
		if (Objects.nonNull(element) && element.isEnum()) {
			List<String> options = Arrays.stream(element.getEnumConstants())
					.map(constant -> ((Enum<?>) constant).name()).toList();
			Set<String> selected = value instanceof List<?> list
					? list.stream().map(String::valueOf).collect(Collectors.toSet())
					// A list saved over an empty one is stored as its comma-separated text.
					: StringUtils.commaDelimitedListToSet(Objects.toString(value, "").replace(" ", ""));
			return new Widget("choices", options, selected, "", "", "1", 0);
		}
		if (type.orElse(null) instanceof Class<?> single && single.isEnum()) {
			List<String> options = Arrays.stream(single.getEnumConstants())
					.map(constant -> ((Enum<?>) constant).name()).toList();
			return new Widget("choice", options, Set.of(String.valueOf(value)), "", "", "1", 0);
		}
		if (value instanceof List<?> || (Objects.nonNull(element) && !element.isEnum())
				|| (value instanceof String text && text.contains(",") && !text.contains(" "))) {
			return list(element, value);
		}
		if (value instanceof Boolean) {
			return new Widget("bool", List.of("true", "false"), Set.of(String.valueOf(value)), "", "",
					"1", 0);
		}
		boolean decimal = type.filter(declared -> declared == BigDecimal.class
				|| declared == Double.class || declared == double.class).isPresent();
		if (!decimal && (value instanceof Integer || value instanceof Long)) {
			return new Widget("int", List.of(), Set.of(), String.valueOf(value), "", "1", 0);
		}
		if (decimal || value instanceof Double || value instanceof BigDecimal) {
			String text = String.valueOf(value);
			int places = text.contains(".") ? Math.max(1, text.length() - text.indexOf('.') - 1) : 0;
			// A whole number in a decimal field still takes a fraction, so its stepper must allow one.
			String step = places > 0 ? BigDecimal.ONE.movePointLeft(places).toPlainString()
					: decimal ? "any" : "1";
			return new Widget("decimal", List.of(), Set.of(), text, "", step, places);
		}
		if (value instanceof String text) {
			var duration = DURATION.matcher(text);
			if (duration.matches()) {
				return new Widget("duration", UNITS, Set.of(), duration.group(1), duration.group(2), "1", 0);
			}
			if (TIME.matcher(text).matches()) {
				return new Widget("time", List.of(), Set.of(), text, "", "1", 0);
			}
		}
		return Widget.of("text");
	}

	/** One field per entry, typed by the element class where known, else by the entries themselves. */
	private static Widget list(Class<?> element, Object value) {
		List<String> items = value instanceof List<?> list
				? list.stream().map(String::valueOf).toList()
				: value instanceof String text && !text.isBlank() ? List.of(text.split(",")) : List.of();
		Object sample = value instanceof List<?> list && !list.isEmpty() ? list.getFirst() : null;
		String kind;
		if (Objects.nonNull(element) ? Number.class.isAssignableFrom(element)
				&& !Integer.class.equals(element) && !Long.class.equals(element)
				: sample instanceof Double || sample instanceof BigDecimal) {
			kind = "decimal";
		}
		else if (Integer.class.equals(element) || Long.class.equals(element)
				|| sample instanceof Integer || sample instanceof Long) {
			kind = "int";
		}
		else if (LocalTime.class.equals(element)
				|| items.stream().anyMatch(item -> TIME.matcher(item).matches())) {
			kind = "time";
		}
		else {
			kind = "text";
		}
		int places = "decimal".equals(kind) ? Math.max(1, items.stream()
				.mapToInt(item -> item.contains(".") ? item.length() - item.indexOf('.') - 1 : 0)
				.max().orElse(1)) : 0;
		String step = places == 0 ? "1" : BigDecimal.ONE.movePointLeft(places).toPlainString();
		return new Widget("list", List.of(), Set.of(), "", "", step, places,
				items.stream().map(String::strip).toList(), kind);
	}

	private static Optional<Class<?>> listElement(Type type) {
		if (type instanceof ParameterizedType generic && generic.getRawType() == List.class
				&& generic.getActualTypeArguments()[0] instanceof Class<?> element) {
			return Optional.of(element);
		}
		return Optional.empty();
	}

	/** One audited change. */
	public record Change(String at, String key, String from, String to, String source) {
	}

	private final SettingsService settings;

	private final SettingChangeService changes;

	private final RestartRequestService restarts;

	private final ChatProviderRequestService chat;

	private final SettingAuditRepository audit;

	private final ZoneId zone;

	/** The providers {@code agent.chat.providers} declares, which the reports' provider picks from. */
	private final List<String> providers;

	public SettingsController(SettingsService settings, SettingChangeService changes,
			RestartRequestService restarts, ChatProviderRequestService chat,
			SettingAuditRepository audit, ZoneId localZone, ChatProperties properties) {
		this.settings = settings;
		this.changes = changes;
		this.restarts = restarts;
		this.chat = chat;
		this.audit = audit;
		this.zone = localZone;
		this.providers = List.copyOf(new TreeSet<>(properties.providers().keySet()));
	}

	/** Names a chat provider, so it is picked from the ones configured rather than typed. */
	static final String REPORT_PROVIDER = "agent.research.model-provider";

	/**
	 * A choice of the configured providers. A value naming none of them — blank, or one since
	 * removed — stays listed first, so the page shows what is set rather than the first option.
	 */
	static Widget providerChoice(List<String> providers, Object value) {
		String current = Objects.toString(value, "").strip();
		List<String> options = new ArrayList<>(providers);
		if (!options.contains(current)) {
			options.addFirst(current);
		}
		return new Widget("choice", List.copyOf(options), Set.of(current), "", "", "1", 0);
	}

	/** The latest changes shown on the page; the whole history is on the Activity page. */
	private static final int RECENT = 5;

	/** The earlier address of the page, which is in the app now; its data is {@code /console/api/settings}. */
	@GetMapping("/console/settings")
	String page(HttpServletRequest request) {
		return AppController.moved(request, "settings");
	}

	/** A change waiting for its code. */
	public record Held(String key, String value, String until) {
	}

	/** Every setting in its group, and what waits: for a code, or for the next start. */
	public record SettingsData(List<Group> groups, int total, long live, Set<String> pending, Held held,
			String refusal, String lastSync, List<Change> history, long historyTotal, boolean restartable,
			String restartHeld, Held chatHeld, String zone) {
	}

	@GetMapping("/console/api/settings")
	@ResponseBody
	SettingsData data(Authentication user) {
		Set<String> pending = this.settings.pendingRestart();
		Map<String, String> descriptions = this.settings.descriptions();
		Map<String, String> seedText = SettingsStore.descriptions();
		Map<String, List<Row>> grouped = new TreeMap<>();
		this.settings.values().forEach((key, value) -> {
			String name = shownAs(key.startsWith("agent.") ? key.substring("agent.".length()) : key);
			String section = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
			String leaf = name.equals(section) ? name : name.substring(section.length() + 1);
			Object fallback = this.settings.defaultOf(key);
			grouped.computeIfAbsent(section, ignored -> new ArrayList<>()).add(new Row(key,
					name, LABELS.getOrDefault(key, title(withinPart(leaf))), descriptions.get(key),
					SettingsService.display(value),
					SettingsService.display(fallback),
					Objects.nonNull(fallback) && !Objects.equals(fallback, value),
					SettingsCatalogue.isLive(key), pending.contains(key),
					pending.contains(key) ? this.settings.startedValue(key).map(SettingsService::display)
							.orElse("(not set)") : null,
					this.settings.heldAbove(key).orElse(null),
					REPORT_PROVIDER.equals(key) ? providerChoice(this.providers, value)
							: widget(key, this.settings.typeOf(key), value)));
		});
		List<Section> sections = grouped.entrySet().stream()
				.map(entry -> new Section(entry.getKey(),
						TITLES.getOrDefault(entry.getKey(), title(entry.getKey())),
						ICONS.getOrDefault(entry.getKey(), "⚙️"),
						seedText.get("agent." + entry.getKey()), switchFirst(entry.getValue())))
				.toList();
		List<Section> shown = new ArrayList<>(sections);
		chatSection(this.chat.choices()).ifPresent(shown::add);
		var history = this.audit.findAllByOrderByAtDesc(PageRequest.of(0, RECENT));
		return new SettingsData(groups(shown), this.settings.values().size(),
				sections.stream().mapToLong(Section::live).sum(), pending,
				this.changes.pending(user.getName())
						.map(change -> new Held(change.key(), SettingsService.display(change.value()),
								stamp(change.expiresAt())))
						.orElse(null),
				this.settings.refusal().map(SettingsService.Refusal::reason).orElse(null),
				this.settings.lastSync().map(this::stamp).orElse(null),
				history.stream().map(row -> new Change(stamp(row.at()), row.key(),
						SettingsService.display(row.oldValue()), SettingsService.display(row.newValue()),
						row.source())).toList(),
				history.getTotalElements(), this.restarts.available(),
				this.restarts.pending(user.getName()).map(this::stamp).orElse(null),
				this.chat.pending(user.getName())
						.map(held -> new Held(CHAT_PROVIDER, held.provider(), stamp(held.until()))).orElse(null),
				this.zone.getId());
	}

	/** Who answers in Telegram, edited as any provider here is; empty where there is nothing to choose. */
	static Optional<Section> chatSection(List<ChatProviderSwitchService.Choice> choices) {
		if (choices.size() < 2) {
			return Optional.empty();
		}
		String answering = choices.stream().filter(ChatProviderSwitchService.Choice::answering)
				.map(ChatProviderSwitchService.Choice::name).findFirst().orElse("");
		String models = choices.stream().map(each -> each.name() + " (" + each.model() + ")")
				.collect(Collectors.joining(", "));
		Row row = new Row(CHAT_PROVIDER, CHAT_PROVIDER, "Model provider",
				"Who answers in Telegram: the same choice as /use in the chat. A switch starts the conversation "
						+ "fresh, and the briefs keep their own provider. Models: " + models + ".",
				answering, "", false, true, false, null, null,
				providerChoice(choices.stream().map(ChatProviderSwitchService.Choice::name).toList(), answering));
		return Optional.of(new Section(CHAT, "Telegram chat", "💬", null, List.of(row)));
	}

	private String stamp(Instant at) {
		return STAMP.format(at.atZone(this.zone));
	}

	/**
	 * Every control posts here. A list arrives as repeated {@code value}s, blank entries dropped and
	 * none at all when every entry is cleared; a duration as {@code amount} and {@code unit}.
	 */
	@PostMapping("/console/settings/propose")
	@ResponseBody
	Answer propose(Authentication user, @RequestParam String key,
			@RequestParam MultiValueMap<String, String> form,
			@RequestParam(required = false) String amount, @RequestParam(required = false) String unit) {
		// Off the whole form: a List<String> parameter splits a single value at its commas.
		List<String> values = form.getOrDefault("value", List.of());
		String value = Objects.nonNull(unit) && UNITS.contains(unit)
				? Objects.toString(amount, "").strip() + unit
				: String.join(",", values.stream()
						.filter(entry -> !entry.isBlank()).toList());
		if (this.settings.typeOf(key).flatMap(SettingsController::listElement).isPresent()
				&& values.stream().anyMatch(each -> each.contains(","))) {
			return Answer.refused("An entry cannot contain a comma, which separates entries. Add them one by one. "
					+ "Nothing was changed.");
		}
		try {
			this.changes.propose(user.getName(), key, value);
			return Answer.done("");
		}
		catch (RefusedChangeException ex) {
			return Answer.refused(ex.getMessage());
		}
		catch (RuntimeException ex) {
			return failed("save", ex);
		}
	}

	@PostMapping("/console/settings/reset")
	@ResponseBody
	Answer reset(Authentication user, @RequestParam String key) {
		try {
			this.changes.reset(user.getName(), key);
			return Answer.done("");
		}
		catch (RefusedChangeException ex) {
			return Answer.refused(ex.getMessage());
		}
		catch (RuntimeException ex) {
			return failed("reset", ex);
		}
	}

	@PostMapping("/console/settings/confirm")
	@ResponseBody
	Answer confirm(Authentication user, @RequestParam String code) {
		try {
			// Or a second post of a code already used; asking for a new change cleared any older answer.
			return this.changes.confirm(user.getName(), code).or(() -> this.changes.justApplied(user.getName()))
					.map(SettingsController::confirmed)
					.orElseGet(() -> Answer.refused("That code did not work. It may have "
							+ "expired or been used up; nothing was changed. Save again for a new code."));
		}
		catch (RefusedChangeException ex) {
			return Answer.refused(ex.getMessage());
		}
		catch (SettingChangeService.CodeSpentException ex) {
			// The class only at warn, which the exception's message is: a Mongo message can carry
			// the address. The trace goes to debug.
			log.warn("Settings confirm failed: {}", ex.getMessage());
			log.debug("Settings confirm failure", ex);
			return Answer.refused("Saving failed, and the code may be used up. The value "
					+ "may not be stored: check it and the history, then save again for a new code.");
		}
		catch (RuntimeException ex) {
			log.warn("Settings confirm failed: {}", ex.getClass().getSimpleName());
			log.debug("Settings confirm failure", ex);
			return Answer.refused("That could not be checked just now. Nothing was changed, "
					+ "and the code still works until it expires: try it again.");
		}
	}

	private static Answer confirmed(SettingChangeService.Applied applied) {
		SettingsService.Saved saved = applied.saved();
		String shown = SettingsService.display(applied.value());
		if (saved.blocked().isPresent()) {
			return Answer.refused(applied.key() + " is saved as " + shown + ", but not in force yet: "
					+ saved.blocked().get());
		}
		String refused = saved.stillRefused().map(reason -> " Another stored value still keeps the "
				+ "sync refused, and the next start fails until it is fixed: " + reason).orElse("");
		return Answer.done(applied.key() + " is now " + shown + ". "
				+ (applied.live() ? "Live: it applies at its next use."
						: saved.pendingRestart() ? "Saved: it applies at the next start, and is listed "
								+ "as pending until then."
								: "It is the value running now.")
				+ refused);
	}

	/**
	 * Any failure of a settings action, said plainly and logged by class only: the stores are keyed
	 * by the signed-in address, and a database message can carry it. The trace goes to debug.
	 */
	private static Answer failed(String action, RuntimeException ex) {
		log.warn("Settings {} failed: {}", action, ex.getClass().getSimpleName());
		log.debug("Settings {} failure", action, ex);
		return Answer.refused("That could not be done just now. Nothing is known to have "
				+ "changed; check the value and try again.");
	}

	@PostMapping("/console/settings/cancel")
	@ResponseBody
	Answer cancel(Authentication user) {
		try {
			this.changes.cancel(user.getName());
			return Answer.done("Cancelled. Nothing was changed.");
		}
		catch (RuntimeException ex) {
			return failed("cancel", ex);
		}
	}

	/** Sends the code for a restart; the settings waiting for a start apply once it is entered. */
	@PostMapping("/console/settings/restart")
	@ResponseBody
	Answer restart(Authentication user) {
		try {
			this.restarts.propose(user.getName());
			return Answer.done("");
		}
		catch (RefusedException ex) {
			return Answer.refused(ex.getMessage());
		}
		catch (RuntimeException ex) {
			log.warn("Restart request failed: {}", ex.getClass().getSimpleName());
			log.debug("Restart request failure", ex);
			return Answer.refused("That could not be done just now. Nothing was restarted; try again.");
		}
	}

	@PostMapping("/console/settings/restart/confirm")
	@ResponseBody
	Answer confirmRestart(Authentication user, @RequestParam String code) {
		try {
			return this.restarts.confirm(user.getName(), code)
					? Answer.done("Restarting. This page reloads by itself once the agent is back, "
							+ "usually within a minute.")
					: Answer.refused("That code did not work. It may have expired or "
							+ "been used up; nothing was restarted. Ask again for a new code.");
		}
		catch (RefusedException ex) {
			return Answer.refused(ex.getMessage());
		}
		catch (RuntimeException ex) {
			log.warn("Restart confirm failed: {}", ex.getClass().getSimpleName());
			log.debug("Restart confirm failure", ex);
			return Answer.refused("That could not be checked just now. Nothing is "
					+ "known to have restarted; reload the page in a minute and look.");
		}
	}

	@PostMapping("/console/settings/restart/cancel")
	@ResponseBody
	Answer cancelRestart(Authentication user) {
		this.restarts.cancel(user.getName());
		return Answer.done("Cancelled. Nothing was restarted.");
	}

	/** Sends the code for a switch of who answers in Telegram: {@code /use}, from here. */
	@PostMapping("/console/settings/chat-provider")
	@ResponseBody
	Answer switchChat(Authentication user, @RequestParam String value) {
		try {
			this.chat.propose(user.getName(), value);
			return Answer.done("");
		}
		catch (RefusedException ex) {
			return Answer.refused(ex.getMessage());
		}
		catch (RuntimeException ex) {
			return failed("chat provider", ex);
		}
	}

	@PostMapping("/console/settings/chat-provider/confirm")
	@ResponseBody
	Answer confirmChat(Authentication user, @RequestParam String code) {
		try {
			return this.chat.confirm(user.getName(), code).map(Answer::done)
					.orElseGet(() -> Answer.refused("That code did not work. It may have expired or been used up; "
							+ "nothing was changed. Choose again for a new code."));
		}
		catch (RefusedException ex) {
			return Answer.refused(ex.getMessage());
		}
		catch (RuntimeException ex) {
			return failed("chat provider confirm", ex);
		}
	}

	@PostMapping("/console/settings/chat-provider/cancel")
	@ResponseBody
	Answer cancelChat(Authentication user) {
		this.chat.cancel(user.getName());
		return Answer.done("Cancelled. Nothing was changed.");
	}
}
