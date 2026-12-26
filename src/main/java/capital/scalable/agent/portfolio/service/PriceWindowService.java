package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.Recomputed;
import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.portfolio.model.ObservedRange;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.model.PriceExtremes;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.portfolio.model.WindowChange;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import capital.scalable.agent.schedule.service.MarketHoursService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Answers "how far has this moved" over each window, from stored bars alone.
 *
 * <p>No broker call, whatever is asked and however many instruments are asked about. That is the
 * point of the store: a figure that would cost one quote per name costs a lookup.
 *
 * <p>A window is answered only when a baseline at or before its target date exists — never by
 * reaching forward to the earliest row and pretending it is a year old.
 *
 * <p>A window containing a suspected split is refused outright: prices either side of one are on
 * different scales, so the arithmetic would be wrong by the split ratio while looking ordinary.
 */
@Service
public class PriceWindowService {

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	/**
	 * How far before the longest window's target the batch read reaches.
	 *
	 * <p>A baseline is the newest row at or before its target, which after a gap may sit some days
	 * earlier. This is how much of a gap the one query tolerates; a baseline older than this reads
	 * as absent. Not a tunable — it is the read's own shape, and widening it only costs bytes.
	 */
	private static final int BASELINE_SLACK_DAYS = 45;

	/** A long weekend and a holiday, the bound on finding the day before this one. */
	private static final int PRECEDING_DAY_LOOKBACK = 10;

	private final PriceHistoryRepository history;

	private final MarketHoursService hours;

	/** Rebuilt when the settings change, so a new column list applies to the next brief. */
	private final Supplier<PriceProperties> properties;

	private final Recomputed<PriceProperties, List<PriceWindow>> windows;

	@Autowired
	public PriceWindowService(PriceHistoryRepository history, MarketHoursService hours,
			LiveSettings settings) {
		this(history, hours, () -> settings.get(PriceProperties.class));
	}

	/** Fixed values, for a test. */
	public PriceWindowService(PriceHistoryRepository history, MarketHoursService hours,
			PriceProperties properties) {
		this(history, hours, () -> properties);
	}

	private PriceWindowService(PriceHistoryRepository history, MarketHoursService hours,
			Supplier<PriceProperties> properties) {
		this.history = history;
		this.hours = hours;
		this.properties = properties;
		this.windows = new Recomputed<>(properties,
				current -> PriceWindow.from(current.changeWindows()));
	}

	/** The configured columns, in order, with year-to-date last. */
	public List<PriceWindow> windows() {
		return this.windows.get();
	}

	/** The keys shown before a reader chooses — the front of the configured list. */
	public List<String> defaultWindowKeys() {
		return windows().stream().limit(this.properties.get().defaultColumns())
				.map(PriceWindow::key).toList();
	}

	/**
	 * How far back one read must reach.
	 *
	 * <p>The widest of everything asked for: the longest configured span and year-to-date, which in
	 * December is nearly a year and in January is nothing.
	 *
	 * <p>Plus the slack a baseline needs when its target lands on a day with no row.
	 */
	private LocalDate readFrom(LocalDate today) {
		LocalDate earliest = today;
		for (PriceWindow window : windows()) {
			LocalDate target = window.baselineTarget(today);
			if (target.isBefore(earliest)) {
				earliest = target;
			}
		}
		return earliest.minusDays(BASELINE_SLACK_DAYS);
	}

	/**
	 * Everything a report needs about one portfolio's prices, in a single query.
	 *
	 * @param prices each instrument's current price, by ISIN
	 */
	public PriceView viewFor(Map<String, BigDecimal> prices, LocalDate today) {
		if (prices.isEmpty()) {
			return PriceView.EMPTY;
		}
		Map<String, List<PriceBar>> bars =
				this.history.between(List.copyOf(prices.keySet()), readFrom(today), today);
		// On a weekend or holiday the stored price is the last session's close, so "today" would be
		// measured against that same close and read as no move. The session it closed is the day.
		LocalDate sessionDay = this.hours.isTradingDay(today) ? today
				: this.hours.previousTradingDay(today, PRECEDING_DAY_LOOKBACK).orElse(today);
		// The newest day any of them has a price: one name's older bar is a stale quote, not a session.
		LocalDate lastPriced = bars.values().stream().flatMap(List::stream).map(PriceBar::date)
				.max(LocalDate::compareTo).filter(day -> !day.isBefore(today.minusDays(PRECEDING_DAY_LOOKBACK)))
				.orElse(sessionDay);

		Map<String, List<WindowChange>> changes = new LinkedHashMap<>();
		Map<String, PriceBar> todays = new LinkedHashMap<>();
		Map<String, Map<String, ObservedRange>> ranges = new LinkedHashMap<>();
		Map<String, BigDecimal> previousCloses = new LinkedHashMap<>();

		prices.forEach((isin, price) -> {
			List<PriceBar> forIsin = bars.getOrDefault(isin, List.of());
			bar(forIsin, today).ifPresent(bar -> todays.put(isin, bar));
			// Only when the baseline really is the day before. A row from further back is a
			// multi-day move, and Holding.dayChangePercent() would present it as one day's with
			// no date attached — the honest place for it is the DAY column, which names its own.
			//
			// The day the price belongs to: measured from a day with no price, it would meet its own
			// close. The bars name it, since the calendar does not know exchange holidays.
			LocalDate priceDay = isCloseOf(forIsin, price, lastPriced) ? lastPriced : sessionDay;
			LocalDate baseline = this.hours.previousTradingDay(priceDay, PRECEDING_DAY_LOOKBACK).orElse(null);
			changes.put(isin, changesFrom(windows(), forIsin, price, priceDay, today));
			ranges.put(isin, extremesPerWindow(forIsin, priceDay, today));
			if (Objects.nonNull(baseline)) {
				bar(forIsin, baseline)
						.filter(bar -> positive(bar.close()))
						.filter(bar -> !hasSuspectedSplitIn(forIsin, bar.date().plusDays(1), today))
						.ifPresent(bar -> previousCloses.put(isin, bar.close()));
			}
		});
		return new PriceView(Map.copyOf(changes), Map.copyOf(todays), Map.copyOf(ranges),
				Map.copyOf(previousCloses));
	}

	/**
	 * How far each instrument moved on one past or present day.
	 *
	 * @param from the close it is measured from, or null when no move is known
	 * @param percents by ISIN; a name missing either close, or split that day, is absent
	 */
	public record DayMoves(LocalDate from, Map<String, BigDecimal> percents) {

		public static final DayMoves NONE = new DayMoves(null, Map.of());
	}

	/**
	 * Measured from the newest earlier day any of them has a price: the calendar does not know exchange
	 * holidays, and one name's older bar is a stale quote, not the day before.
	 */
	public DayMoves movesOn(List<String> isins, LocalDate day) {
		if (isins.isEmpty()) {
			return DayMoves.NONE;
		}
		Map<String, List<PriceBar>> bars =
				this.history.between(isins, day.minusDays(PRECEDING_DAY_LOOKBACK), day);
		LocalDate from = bars.values().stream().flatMap(List::stream).map(PriceBar::date)
				.filter(date -> date.isBefore(day)).max(LocalDate::compareTo).orElse(null);
		if (Objects.isNull(from)) {
			return DayMoves.NONE;
		}
		Map<String, BigDecimal> percents = new LinkedHashMap<>();
		bars.forEach((isin, stored) -> {
			BigDecimal before = bar(stored, from).map(PriceBar::close).orElse(null);
			BigDecimal close = bar(stored, day).map(PriceBar::close).orElse(null);
			if (positive(before) && positive(close) && !hasSuspectedSplitIn(stored, day, day)) {
				percents.put(isin, close.subtract(before).divide(before, Decimals.MATH).multiply(HUNDRED));
			}
		});
		return percents.isEmpty() ? DayMoves.NONE : new DayMoves(from, Map.copyOf(percents));
	}

	/** Whether the price is that day's close itself. */
	private static boolean isCloseOf(List<PriceBar> bars, BigDecimal price, LocalDate day) {
		return Objects.nonNull(price) && bar(bars, day).map(PriceBar::close)
				.filter(close -> price.compareTo(close) == 0).isPresent();
	}

	/** Year-to-date counts from the reader's own year, every other window from the price's day. */
	private static LocalDate baselineTarget(PriceWindow window, LocalDate priceDay, LocalDate today) {
		return window.baselineTarget(window.isYearToDate() ? today : priceDay);
	}

	/**
	 * A whole portfolio's answers, read once.
	 *
	 * @param previousCloses the preceding trading day's close, present only where that exact day
	 *     was recorded — what a day-change figure may be built from
	 */
	public record PriceView(
			Map<String, List<WindowChange>> changes,
			Map<String, PriceBar> today,
			Map<String, Map<String, ObservedRange>> extremes,
			Map<String, BigDecimal> previousCloses) {

		public static final PriceView EMPTY =
				new PriceView(Map.of(), Map.of(), Map.of(), Map.of());

		public List<WindowChange> changesFor(String isin) {
			return this.changes.getOrDefault(isin, List.of());
		}

		/** This instrument's observed range per window, keyed by the window's extremes key. */
		public Map<String, ObservedRange> extremesFor(String isin) {
			return this.extremes.getOrDefault(isin, Map.of());
		}
	}

	/**
	 * The observed high and low over each configured window.
	 *
	 * <p>From bars already in hand, so offering a range for every window costs nothing beyond the
	 * one read the changes needed.
	 *
	 * <p>Offered only where history spans the window. The extremes of whatever happens to be stored
	 * are not the window's: two days of bars under a "365d range" label read as a year's span, and
	 * the less history behind it, the more confident the figure looks and the more wrong it is.
	 *
	 * <p>Its own test, not the change's, and a stricter one. A change needs a single baseline
	 * close; a range needs bars carrying a high and a low, which a chart-seeded row does not have.
	 * A year of seeded closes backs a year's change and contributes nothing to a year's extremes.
	 *
	 * <p>A split inside the window is refused on the same grounds the change is: the high and the
	 * low would come from either side of it, making the span wrong by the split ratio.
	 */
	private Map<String, ObservedRange> extremesPerWindow(List<PriceBar> bars, LocalDate priceDay,
			LocalDate today) {
		Map<String, ObservedRange> out = new LinkedHashMap<>();
		for (PriceWindow window : windows()) {
			// From the day AFTER the baseline. The change measures from that day, so including it
			// in the range would make "1d range" span yesterday and today — wider than its own
			// label, and visibly so the morning after a gap.
			LocalDate from = baselineTarget(window, priceDay, today).plusDays(1);
			out.put(window.extremesKey(), rangeOver(bars, from, today));
		}
		return Map.copyOf(out);
	}

	/**
	 * One window's range, or the reason it has none.
	 *
	 * <p>Coverage is asked of the bars that can actually set an extreme, at or before the window's
	 * own first day — not before it. The 1d window opens today, so the day an instrument is first
	 * captured backs its 1d range and nothing longer.
	 *
	 * <p>What this still tolerates is a gap wholly inside the window: capture running at the span's
	 * start and again at its end, with nothing between, narrows the range without declining it. The
	 * dates in the tooltip are what expose that, and they are always the observed ones.
	 */
	private static ObservedRange rangeOver(List<PriceBar> bars, LocalDate from, LocalDate to) {
		// History first, then the split — the order changeFrom asks in. A window with neither has
		// no range for the plainer of the two reasons, and that is the one to give.
		List<PriceBar> usable = withExtremes(bars);
		if (latestOnOrBefore(usable, from).isEmpty()) {
			return ObservedRange.unavailable(ObservedRange.Unavailable.NOT_ENOUGH_HISTORY);
		}
		if (hasSuspectedSplitIn(bars, from, to)) {
			return ObservedRange.unavailable(ObservedRange.Unavailable.SUSPECTED_SPLIT);
		}
		// History reaches the window and nothing was recorded inside it. Saying "not enough
		// history yet" here would state a shortage this instrument does not have.
		return extremesOf(bars, from, to).map(ObservedRange::of)
				.orElseGet(() -> ObservedRange.unavailable(
						ObservedRange.Unavailable.NOTHING_RECORDED));
	}

	/**
	 * The bars that can set a high or a low.
	 *
	 * <p>A seeded row holds a close and no more, so it backs a change and is invisible to a range.
	 * Counting it as coverage is what let three captured days render under a "365d range" label.
	 */
	private static List<PriceBar> withExtremes(List<PriceBar> bars) {
		return bars.stream()
				.filter(bar -> Objects.nonNull(bar.high()) && Objects.nonNull(bar.low()))
				.toList();
	}

	private static List<WindowChange> changesFrom(List<PriceWindow> windows, List<PriceBar> bars,
			BigDecimal price, LocalDate priceDay, LocalDate today) {
		List<WindowChange> out = new ArrayList<>();
		for (PriceWindow window : windows) {
			out.add(changeFrom(bars, price, priceDay, today, window));
		}
		return List.copyOf(out);
	}

	/**
	 * One window, decided entirely from bars already in hand.
	 *
	 * <p>Pure, so the batched read and a single-instrument lookup cannot drift apart: both call
	 * this, and it is the only place a window's rules live.
	 */
	private static WindowChange changeFrom(List<PriceBar> bars, BigDecimal price, LocalDate priceDay,
			LocalDate today, PriceWindow window) {
		if (!positive(price)) {
			// Distinct from having no history: the store may hold a year for this name, and
			// waiting will never supply a price the broker did not quote.
			return WindowChange.unavailable(window, WindowChange.Unavailable.NOT_PRICED);
		}
		Optional<PriceBar> baseline = latestOnOrBefore(bars, baselineTarget(window, priceDay, today));
		if (baseline.isEmpty() || !positive(baseline.get().close())) {
			return WindowChange.unavailable(window, WindowChange.Unavailable.NO_BASELINE);
		}
		PriceBar from = baseline.get();

		// From the day after the baseline: a split recorded ON the baseline day already left that
		// row's close on the new scale, so comparing to it is sound.
		if (hasSuspectedSplitIn(bars, from.date().plusDays(1), today)) {
			return WindowChange.unavailable(window, WindowChange.Unavailable.SUSPECTED_SPLIT);
		}

		BigDecimal percent = price.subtract(from.close())
				.divide(from.close(), Decimals.MATH)
				.multiply(HUNDRED);
		return WindowChange.of(window, percent, from.close(), from.date());
	}

	private static Optional<PriceBar> bar(List<PriceBar> bars, LocalDate on) {
		return bars.stream().filter(bar -> bar.date().equals(on)).findFirst();
	}


	private static Optional<PriceBar> latestOnOrBefore(List<PriceBar> bars, LocalDate target) {
		return bars.stream().filter(bar -> !bar.date().isAfter(target))
				.reduce((first, second) -> second);
	}

	/** Whether a suspected split falls on a bar in the closed range; the earnings reaction asks too. */
	public static boolean hasSuspectedSplitIn(List<PriceBar> bars, LocalDate from, LocalDate to) {
		return bars.stream()
				.filter(bar -> !bar.date().isBefore(from) && !bar.date().isAfter(to))
				.anyMatch(PriceBar::isSuspectedSplit);
	}

	private static Optional<PriceExtremes> extremesOf(List<PriceBar> bars, LocalDate from,
			LocalDate to) {
		List<PriceBar> within = bars.stream()
				.filter(bar -> !bar.date().isBefore(from) && !bar.date().isAfter(to))
				.toList();
		PriceBar highest = within.stream().filter(bar -> Objects.nonNull(bar.high()))
				.reduce((a, b) -> b.high().compareTo(a.high()) > 0 ? b : a).orElse(null);
		PriceBar lowest = within.stream().filter(bar -> Objects.nonNull(bar.low()))
				.reduce((a, b) -> b.low().compareTo(a.low()) < 0 ? b : a).orElse(null);
		if (Objects.isNull(highest) || Objects.isNull(lowest)) {
			return Optional.empty();
		}
		return Optional.of(new PriceExtremes(highest.high(), highest.date(),
				lowest.low(), lowest.date()));
	}



	private static boolean positive(BigDecimal value) {
		return Objects.nonNull(value) && value.compareTo(BigDecimal.ZERO) > 0;
	}
}
