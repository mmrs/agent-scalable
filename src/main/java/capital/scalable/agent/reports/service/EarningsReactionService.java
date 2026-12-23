package capital.scalable.agent.reports.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.function.Supplier;

import capital.scalable.agent.config.EarningsReactionProperties;
import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Entry;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Refresh;
import capital.scalable.agent.market.repository.EarningsHistoryRepository;
import capital.scalable.agent.market.repository.EarningsHistoryRepository.History;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.portfolio.service.PriceWindowService;
import capital.scalable.agent.reports.model.EarningsReactionReport;
import capital.scalable.agent.reports.model.EarningsReactionReport.Coverage;
import capital.scalable.agent.reports.model.EarningsReactionReport.EpsCheck;
import capital.scalable.agent.reports.model.EarningsReactionReport.Event;
import capital.scalable.agent.reports.model.EarningsReactionReport.InstrumentHistory;
import capital.scalable.agent.reports.model.EarningsReactionReport.State;
import capital.scalable.agent.reports.model.EarningsReactionReport.Tag;
import capital.scalable.agent.reports.model.EarningsReactionReport.Window;
import capital.scalable.agent.schedule.service.MarketHoursService;

import org.springframework.stereotype.Service;

/**
 * Measures every stored report against the stored daily bars and quarters. No broker and no
 * provider call.
 *
 * <p>The base is always the close before the reporting date: the venue trades past the US close, so
 * a base on the reporting date would miss the first hour of an after-close reaction.
 *
 * <p>Trading days are the configured weekdays minus any on which no instrument has a bar — the
 * agent holds no holiday calendar, and a holiday is the one day every capture comes back empty.
 */
@Service
public class EarningsReactionService {

	/** The bound on walking back to a base close; a long weekend plus a holiday. */
	private static final int BASE_LOOKBACK_DAYS = 10;

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	private final EarningsCalendarRepository calendar;

	private final EarningsHistoryRepository quarters;

	private final PriceHistoryRepository prices;

	private final MarketHoursService hours;

	/** Read at each use, so a changed setting applies without a restart. */
	private final Supplier<EarningsReactionProperties> settings;

	private final Clock clock;

	private final ZoneId localZone;

	public EarningsReactionService(EarningsCalendarRepository calendar,
			EarningsHistoryRepository quarters, PriceHistoryRepository prices,
			MarketHoursService hours, Supplier<EarningsReactionProperties> settings, Clock clock,
			ZoneId localZone) {
		this.calendar = calendar;
		this.quarters = quarters;
		this.prices = prices;
		this.hours = hours;
		this.settings = settings;
		this.clock = clock;
		this.localZone = localZone;
	}

	/** Every measured event, before it is split into the page's sections. */
	public record Measured(List<Event> events, int setAside, LocalDate lastClosed,
			Optional<Refresh> refresh) {
	}

	public EarningsReactionReport build(PortfolioService.Stamp stamp) {
		Instant now = Instant.now(this.clock);
		Measured measured = measure(now);

		List<Event> active = new ArrayList<>();
		Map<String, List<Event>> done = new LinkedHashMap<>();
		for (Event event : measured.events()) {
			Window decides = event.window(this.settings.get().activeUntil());
			if (Objects.nonNull(decides) && decides.state() == State.NOT_YET) {
				active.add(event);
			}
			else {
				done.computeIfAbsent(event.isin(), isin -> new ArrayList<>()).add(event);
			}
		}
		active.sort(Comparator.comparing(Event::reportedOn).reversed()
				.thenComparing(Event::name, String.CASE_INSENSITIVE_ORDER));
		List<InstrumentHistory> history = new ArrayList<>();
		done.forEach((isin, events) -> {
			events.sort(Comparator.comparing(Event::reportedOn).reversed());
			Event newest = events.get(0);
			history.add(new InstrumentHistory(isin, newest.name(), newest.symbol(), newest.tag(),
					newest.nextReport(),
					List.copyOf(events)));
		});
		history.sort(Comparator.comparing(InstrumentHistory::name, String.CASE_INSENSITIVE_ORDER));

		List<Window> windows = measured.events().stream().flatMap(e -> e.windows().stream()).toList();
		Coverage coverage = new Coverage(measured.setAside(),
				(int) measured.events().stream().filter(e -> Objects.isNull(e.epsActual())).count(),
				(int) measured.events().stream().filter(Event::timingUnknown).count(),
				(int) windows.stream().filter(w -> w.state() == State.NO_BASE_BAR
						|| w.state() == State.NO_END_BAR).count(),
				(int) windows.stream().filter(w -> w.state() == State.SUSPECTED_SPLIT).count(),
				(int) measured.events().stream().filter(e -> !e.epsComparable()).count(),
				(int) measured.events().stream().filter(e -> Objects.nonNull(e.epsActual())
						&& e.epsCheck() == EpsCheck.NOT_CHECKED).count());

		LocalDateTime local = LocalDateTime.ofInstant(now, this.localZone);
		LocalDateTime tagsAsOf = measured.refresh().filter(Refresh::knowsHeld)
				.map(refresh -> LocalDateTime.ofInstant(refresh.completedAt(), this.localZone))
				.orElse(null);
		return new EarningsReactionReport(local.toLocalDate(),
				local.toLocalTime().truncatedTo(ChronoUnit.MINUTES), stamp.sessionMode(),
				stamp.agentMode(), this.settings.get().windows(), this.settings.get().activeUntil(),
				List.copyOf(active),
				List.copyOf(history), coverage, tagsAsOf,
				this.calendar.earliestDateHeld().orElse(null));
	}

	/**
	 * Events with a window of these lengths whose last day is {@code closedOn}, holdings first —
	 * what the digest's first slot names. Computed here so its figure is the report's.
	 */
	public List<Closed> closedOn(LocalDate closedOn, List<Integer> windowDays) {
		Measured measured = measure(Instant.now(this.clock));
		List<Closed> out = new ArrayList<>();
		for (Event event : measured.events()) {
			for (Window window : event.windows()) {
				if (windowDays.contains(window.days()) && closedOn.equals(window.endsOn())
						&& window.state() != State.NOT_YET) {
					out.add(new Closed(event, window));
				}
			}
		}
		out.sort(Comparator.comparing((Closed closed) -> closed.event().tag() != Tag.HELD)
				.thenComparing(closed -> closed.window().days())
				.thenComparing(closed -> closed.event().name(), String.CASE_INSENSITIVE_ORDER));
		return List.copyOf(out);
	}

	/** {@link #closedOn} for the newest session that has closed, which is what a morning names. */
	public List<Closed> closedAtLastClose(List<Integer> windowDays) {
		LocalDate lastClosed = this.hours.lastClosedTradingDay(Instant.now(this.clock),
				BASE_LOOKBACK_DAYS).orElse(null);
		return Objects.isNull(lastClosed) ? List.of() : closedOn(lastClosed, windowDays);
	}

	/** One window that closed on the day asked about. */
	public record Closed(Event event, Window window) {
	}

	Measured measure(Instant now) {
		LocalDate lastClosed = this.hours.lastClosedTradingDay(now, BASE_LOOKBACK_DAYS)
				.orElse(LocalDate.ofInstant(now, this.localZone));
		Optional<Refresh> refresh = this.calendar.readRefresh();
		LocalDate earliest = this.calendar.earliestDateHeld().orElse(null);
		if (Objects.isNull(earliest) || earliest.isAfter(lastClosed.plusDays(1))) {
			return new Measured(List.of(), 0, lastClosed, refresh);
		}
		LocalDate today = LocalDate.ofInstant(now, this.localZone);
		// No ISIN, no bars to measure it on.
		List<Entry> passed = this.calendar.inRange(earliest, today).stream()
				.filter(entry -> Objects.nonNull(entry.isin())).toList();

		List<Entry> chosen = new ArrayList<>();
		int setAside = 0;
		for (Entry entry : passed) {
			if (supersededBy(entry, passed).isPresent()) {
				setAside++;
			}
			else {
				chosen.add(entry);
			}
		}
		if (chosen.isEmpty()) {
			return new Measured(List.of(), setAside, lastClosed, refresh);
		}

		// Every followed instrument's bars, not only the reporters': a closed day is one on which
		// none of them has a bar, and one instrument's gap must not read as the venue shut.
		List<Entry> all = this.calendar.inRange(earliest, today.plusYears(1));
		List<String> isins = all.stream().map(Entry::isin).filter(Objects::nonNull).distinct()
				.toList();
		LocalDate readFrom = earliest.minusDays(BASE_LOOKBACK_DAYS);
		Map<String, List<PriceBar>> bars = this.prices.between(isins, readFrom, lastClosed);
		Set<LocalDate> barDays = new HashSet<>();
		bars.values().forEach(list -> list.forEach(bar -> barDays.add(bar.date())));
		TreeSet<LocalDate> sessions = new TreeSet<>();
		for (LocalDate day = readFrom; !day.isAfter(lastClosed); day = day.plusDays(1)) {
			if (this.hours.isTradingDay(day) && barDays.contains(day)) {
				sessions.add(day);
			}
		}

		Tagger tagger = Tagger.of(refresh, all);
		// The soonest date after today per instrument, as stored; the sweep retires moved dates.
		Map<String, LocalDate> next = new LinkedHashMap<>();
		all.stream().filter(entry -> entry.date().isAfter(today) && Objects.nonNull(entry.isin()))
				.forEach(entry -> next.merge(entry.isin(), entry.date(),
						(a, b) -> a.isBefore(b) ? a : b));
		// A row written before the currency was stored borrows its symbol's newest one: a
		// company's EPS stays in one currency, and the sweep only rewrites recent rows.
		Map<String, String> currencies = new HashMap<>();
		all.stream().filter(entry -> Objects.nonNull(entry.epsCurrency()))
				.sorted(Comparator.comparing(Entry::date))
				.forEach(entry -> currencies.put(entry.symbol(), entry.epsCurrency()));
		Map<String, History> histories = this.quarters.byIsin(
				chosen.stream().map(Entry::isin).filter(Objects::nonNull).distinct().toList());
		List<Event> events = new ArrayList<>();
		for (Entry entry : chosen) {
			events.add(measure(entry, bars.getOrDefault(entry.isin(), List.of()), sessions,
					lastClosed, tagger.tagFor(entry), next.get(entry.isin()),
					histories.get(entry.isin()), Objects.nonNull(entry.epsCurrency())
							? entry.epsCurrency() : currencies.get(entry.symbol())));
		}
		return new Measured(List.copyOf(events), setAside, lastClosed, refresh);
	}

	private Event measure(Entry entry, List<PriceBar> bars, TreeSet<LocalDate> sessions,
			LocalDate lastClosed, Tag tag, LocalDate nextReport, History history,
			String epsCurrency) {
		LocalDate reported = entry.date();
		LocalDate base = sessions.lower(reported);
		PriceBar baseBar = Objects.isNull(base) ? null : bar(bars, base);

		// Sessions after the base, then projected past the last closed day on the configured
		// weekdays, so a window not yet reached still carries the date it will close on.
		LocalDate anchor = Objects.isNull(base) ? reported.minusDays(1) : base;
		List<LocalDate> after = new ArrayList<>(sessions.tailSet(anchor, false));
		LocalDate cursor = anchor.isAfter(lastClosed) ? anchor : lastClosed;
		// Bounded, so a configuration naming no trading days ends rather than walking for ever.
		LocalDate horizon = cursor.plusYears(1);
		while (after.size() < this.settings.get().longestWindow() + BASE_LOOKBACK_DAYS
				&& cursor.isBefore(horizon)) {
			cursor = cursor.plusDays(1);
			if (this.hours.isTradingDay(cursor)) {
				after.add(cursor);
			}
		}
		int dayOneIndex = 0;
		while (dayOneIndex < after.size()
				&& (entry.time().pricedOnTheDay() ? after.get(dayOneIndex).isBefore(reported)
						: !after.get(dayOneIndex).isAfter(reported))) {
			dayOneIndex++;
		}

		List<Window> windows = new ArrayList<>();
		for (int days : this.settings.get().windows()) {
			int index = dayOneIndex + days - 1;
			LocalDate end = index < after.size() ? after.get(index) : null;
			windows.add(window(days, end, base, baseBar, bars, lastClosed));
		}
		LocalDate dayOne = dayOneIndex < after.size() ? after.get(dayOneIndex) : null;
		return new Event(entry.isin(), entry.name(), entry.symbol(), tag, reported, entry.time(),
				base, Objects.isNull(baseBar) ? null : baseBar.close(), dayOne, dayOneIndex + 1,
				entry.epsEstimate(), entry.epsActual(), epsCurrency,
				check(entry, history), List.copyOf(windows), nextReport);
	}

	private static Window window(int days, LocalDate end, LocalDate base, PriceBar baseBar,
			List<PriceBar> bars, LocalDate lastClosed) {
		if (Objects.isNull(end) || end.isAfter(lastClosed)) {
			return new Window(days, end, State.NOT_YET, null);
		}
		if (Objects.isNull(baseBar) || !positive(baseBar.close())) {
			return new Window(days, end, State.NO_BASE_BAR, null);
		}
		PriceBar endBar = bar(bars, end);
		if (Objects.isNull(endBar) || !positive(endBar.close())) {
			return new Window(days, end, State.NO_END_BAR, null);
		}
		// From the day after the base: a split on the base day already left its close on the new scale.
		if (PriceWindowService.hasSuspectedSplitIn(bars, base.plusDays(1), end)) {
			return new Window(days, end, State.SUSPECTED_SPLIT, null);
		}
		BigDecimal percent = endBar.close().subtract(baseBar.close())
				.divide(baseBar.close(), Decimals.MATH).multiply(HUNDRED);
		return new Window(days, end, State.MEASURED, percent);
	}

	/**
	 * The entry this one gives way to, if any. Without an actual: any entry of the same instrument
	 * within the span that has one. With an actual: an earlier one within the span that also has one.
	 */
	private Optional<Entry> supersededBy(Entry entry, List<Entry> all) {
		long span = this.settings.get().sameReportWithin().toDays();
		return all.stream()
				.filter(other -> other != entry && Objects.equals(other.isin(), entry.isin()))
				.filter(Entry::reported)
				.filter(other -> Math.abs(ChronoUnit.DAYS.between(entry.date(), other.date())) <= span)
				.filter(other -> !entry.reported() || other.date().isBefore(entry.date()))
				.findFirst();
	}

	/**
	 * Each figure against the largest earlier actual, either sign. Against the estimate alone a
	 * real miss on a small estimate read as a mismatch, and a scale error shared by both did not.
	 */
	private EpsCheck check(Entry entry, History history) {
		List<BigDecimal> earlier = Objects.isNull(history) ? List.of()
				: history.actualsBefore(entry.date());
		// One quarter is no scale: SpaceX's first profit after a single small loss read as a mismatch.
		if (earlier.size() < this.settings.get().epsCheckMinQuarters()) {
			return EpsCheck.NOT_CHECKED;
		}
		BigDecimal scale = earlier.stream().map(BigDecimal::abs)
				.max(Comparator.naturalOrder()).orElse(null);
		if (Objects.isNull(scale) || scale.signum() == 0) {
			return EpsCheck.NOT_CHECKED;
		}
		BigDecimal limit = scale.multiply(this.settings.get().epsMismatchRatio());
		boolean off = Stream.of(entry.epsEstimate(), entry.epsActual())
				.filter(Objects::nonNull)
				.anyMatch(figure -> figure.abs().compareTo(limit) > 0);
		return off ? EpsCheck.NOT_COMPARABLE : EpsCheck.CONSISTENT;
	}

	private static PriceBar bar(List<PriceBar> bars, LocalDate on) {
		return bars.stream().filter(bar -> bar.date().equals(on)).findFirst().orElse(null);
	}

	private static boolean positive(BigDecimal value) {
		return Objects.nonNull(value) && value.signum() > 0;
	}

	/** Held, watched or gone, by ISIN, so a symbol corrected since still finds its instrument. */
	private record Tagger(Set<String> held, Set<String> swept, boolean known) {

		static Tagger of(Optional<Refresh> refresh, List<Entry> entries) {
			if (refresh.isEmpty() || !refresh.get().knowsHeld()) {
				return new Tagger(Set.of(), Set.of(), false);
			}
			Set<String> heldSymbols = Set.copyOf(refresh.get().heldSymbols());
			Set<String> sweptSymbols = Set.copyOf(refresh.get().sweptSymbols());
			Set<String> held = new HashSet<>();
			Set<String> swept = new HashSet<>();
			for (Entry entry : entries) {
				if (heldSymbols.contains(entry.symbol())) {
					held.add(entry.isin());
				}
				if (sweptSymbols.contains(entry.symbol())) {
					swept.add(entry.isin());
				}
			}
			return new Tagger(held, swept, true);
		}

		Tag tagFor(Entry entry) {
			if (!this.known) {
				return Tag.UNKNOWN;
			}
			if (this.held.contains(entry.isin())) {
				return Tag.HELD;
			}
			return this.swept.contains(entry.isin()) ? Tag.WATCHED : Tag.NOT_FOLLOWED;
		}
	}
}
