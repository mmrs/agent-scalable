package capital.scalable.agent.reports.model;

import java.util.Locale;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.portfolio.model.PriceWindow;

/**
 * Everything one portfolio brief renders from.
 *
 * <p>Assembled by the server, never by the caller. The caller supplies {@link ReportFindings} and
 * nothing else, so no figure in a report can originate outside the engine.
 *
 * @param sessionMode stamped on every artifact, and {@code UNKNOWN} is stamped as UNKNOWN — a
 *     report that claims READ-ONLY without proof is worse than one that admits it does not know
 * @param researchOmitted true when no findings were supplied, so the document can say so rather
 *     than leaving a silently empty section that reads as "no news"
 */
public record PortfolioReport(
		LocalDate date,
		String currency,
		SessionMode sessionMode,
		String agentMode,
		BigDecimal totalValue,
		BigDecimal cash,
		BigDecimal unrealisedAbsolute,
		BigDecimal unrealisedPercent,
		List<Verdict> actionable,
		List<Verdict> holdings,
		List<String> issues,
		ReportFindings findings,
		boolean researchOmitted,
		/**
		 * When the underlying reads were taken, and what they cost.
		 *
		 * <p>Stated on the brief because the date alone does not say how current it is: a brief generated at
		 * 09:00 and one at 17:30 carry the same date and describe different days. The call count is there for
		 * the same reason the usage tally exists — a figure nobody can see is a figure nobody manages.
		 */
		LocalTime generatedAt,
		long brokerCalls,
		/**
		 * Today's move, or null when the broker reported no previous close for anything.
		 *
		 * <p>Null is rendered as a dash rather than as zero. Nothing has recorded a previous close
		 * on this account since 31 July, so a dash is the honest reading and is what the previous
		 * system has been printing since.
		 */
		BigDecimal dayChangeAbsolute,
		BigDecimal dayChangePercent,
		/**
		 * Instruments watched but not held.
		 *
		 * <p>The brief listed these before the port and did not after, which is a capability disappearing
		 * rather than a layout difference: a watched name exists precisely because the user asked to be told
		 * about it, and a brief that silently drops the list answers a question nobody asked.
		 */
		List<WatchItem> watchlist,
		/**
		 * What the price store knows about each instrument, keyed by ISIN.
		 *
		 * <p>Empty for a name it has not seen. The brief renders those as dashes with a reason,
		 * never as zeroes — a window with no history and a window that did not move are different
		 * claims.
		 */
		Map<String, InstrumentPrices> prices,
		/** The change columns offered, in order — see {@link #windows()}. */
		List<PriceWindow> windows,
		/** Which of them start visible, by key. */
		List<String> defaultColumns,
		/**
		 * Reporting dates from the stored earnings calendar, held and watched names alike.
		 *
		 * <p>The server's own, so the dates no longer depend on a model's searches: a run whose
		 * research came back empty used to print no dates at all.
		 */
		List<UpcomingEarnings> calendar,
		/**
		 * How many days ahead the calendar was read; null when no calendar was wired, and the list
		 * is then the researched dates alone.
		 */
		Integer calendarDays,
		/** Why the stored calendar may be missing names, or null when its last sweep saw them all. */
		String calendarCaveat,
		/**
		 * When the stored research was written, or null for a brief with none behind it. The figures
		 * are read as the page opens, so this and {@link #generatedAt} are two different moments.
		 */
		LocalDateTime researchedAt) {

	/** The brief as it was before the research time was carried: nothing says when it was written. */
	public PortfolioReport(LocalDate date, String currency, SessionMode sessionMode, String agentMode,
			BigDecimal totalValue, BigDecimal cash, BigDecimal unrealisedAbsolute,
			BigDecimal unrealisedPercent, List<Verdict> actionable, List<Verdict> holdings,
			List<String> issues, ReportFindings findings, boolean researchOmitted,
			LocalTime generatedAt, long brokerCalls, BigDecimal dayChangeAbsolute,
			BigDecimal dayChangePercent, List<WatchItem> watchlist,
			Map<String, InstrumentPrices> prices, List<PriceWindow> windows,
			List<String> defaultColumns, List<UpcomingEarnings> calendar, Integer calendarDays,
			String calendarCaveat) {
		this(date, currency, sessionMode, agentMode, totalValue, cash, unrealisedAbsolute,
				unrealisedPercent, actionable, holdings, issues, findings, researchOmitted,
				generatedAt, brokerCalls, dayChangeAbsolute, dayChangePercent, watchlist, prices,
				windows, defaultColumns, calendar, calendarDays, calendarCaveat, null);
	}

	/** A brief with no stored calendar behind it — research dates only. */
	public PortfolioReport(LocalDate date, String currency, SessionMode sessionMode, String agentMode,
			BigDecimal totalValue, BigDecimal cash, BigDecimal unrealisedAbsolute,
			BigDecimal unrealisedPercent, List<Verdict> actionable, List<Verdict> holdings,
			List<String> issues, ReportFindings findings, boolean researchOmitted,
			LocalTime generatedAt, long brokerCalls, BigDecimal dayChangeAbsolute,
			BigDecimal dayChangePercent, List<WatchItem> watchlist,
			Map<String, InstrumentPrices> prices, List<PriceWindow> windows,
			List<String> defaultColumns) {
		this(date, currency, sessionMode, agentMode, totalValue, cash, unrealisedAbsolute,
				unrealisedPercent, actionable, holdings, issues, findings, researchOmitted,
				generatedAt, brokerCalls, dayChangeAbsolute, dayChangePercent, watchlist, prices,
				windows, defaultColumns, List.of(), null, null, null);
	}

	public PortfolioReport {
		calendar = Objects.isNull(calendar) ? List.of() : List.copyOf(calendar);
		actionable = List.copyOf(actionable);
		holdings = List.copyOf(holdings);
		issues = List.copyOf(issues);
		watchlist = Objects.isNull(watchlist) ? List.of() : List.copyOf(watchlist);
		prices = Objects.isNull(prices) ? Map.of() : Map.copyOf(prices);
		windows = Objects.isNull(windows) ? List.of() : List.copyOf(windows);
		defaultColumns = Objects.isNull(defaultColumns) ? List.of() : List.copyOf(defaultColumns);
	}

	/** Holdings named on the allocation bar; the rest share one slice. */
	private static final int ALLOCATION_NAMED = 6;

	/** Below one unit of currency a price needs four places to say anything; above it, two. */
	private static final int FINE_SCALE = 4;

	/**
	 * One segment of the allocation bar.
	 *
	 * @param share of the positions' combined value, in percent — the segment's width, nothing more
	 * @param count holdings in the segment: one for a named slice, the rest for the last
	 */
	public record Slice(String name, BigDecimal value, BigDecimal share, int count) {
	}

	/**
	 * The largest holdings by value, then everything else as one slice.
	 *
	 * <p>Summed here rather than in the template, so the "others" figure is the server's like every
	 * other number on the page. Holdings with no value are left out rather than counted as zero.
	 */
	public List<Slice> allocation() {
		List<Verdict> valued = this.holdings.stream()
				.filter(holding -> Objects.nonNull(holding.value()))
				.sorted(Comparator.comparing(Verdict::value).reversed())
				.toList();
		BigDecimal total = valued.stream().map(Verdict::value).reduce(BigDecimal.ZERO, BigDecimal::add);
		if (total.signum() <= 0) {
			return List.of();
		}
		List<Slice> slices = new ArrayList<>();
		// One holding left over is named like the rest: a "1 others" slice hides a name to save none.
		int named = valued.size() == ALLOCATION_NAMED + 1 ? valued.size() : ALLOCATION_NAMED;
		valued.stream().limit(named)
				.forEach(holding -> slices.add(slice(holding.name(), holding.value(), total, 1)));
		List<Verdict> rest = valued.stream().skip(named).toList();
		if (!rest.isEmpty()) {
			BigDecimal value = rest.stream().map(Verdict::value).reduce(BigDecimal.ZERO, BigDecimal::add);
			slices.add(slice(rest.size() + " others", value, total, rest.size()));
		}
		return List.copyOf(slices);
	}

	private static Slice slice(String name, BigDecimal value, BigDecimal total, int count) {
		return new Slice(name, value,
				value.multiply(BigDecimal.valueOf(100)).divide(total, 3, RoundingMode.HALF_UP), count);
	}

	/** Actionable SELLs, in the server's order. */
	public List<Verdict> actionableSells() {
		return this.actionable.stream().filter(verdict -> verdict.action() == Action.SELL).toList();
	}

	/** Actionable BUYs, in the server's order. */
	public List<Verdict> actionableBuys() {
		return this.actionable.stream().filter(verdict -> verdict.action() == Action.BUY).toList();
	}

	/** An amount as the page prints money: "€67.23", "-€1.20". A null is a dash. */
	public String money(BigDecimal amount) {
		return signed(amount, 2);
	}

	/**
	 * A per-share price: as {@link #money}, but four places below one unit, where two would read
	 * a €0.46 penny stock as a round figure. The average cost arrives with six, which no reader wants.
	 */
	public String price(BigDecimal amount) {
		return Objects.isNull(amount) ? "—" : signed(amount, priceScale(amount));
	}

	/** {@link #money} without the sign of the currency, for table cells under a money heading. */
	public String figure(BigDecimal amount) {
		return Objects.isNull(amount) ? "—" : plain(amount, 2);
	}

	/** {@link #price} without the sign of the currency. */
	public String priceFigure(BigDecimal amount) {
		return Objects.isNull(amount) ? "—" : plain(amount, priceScale(amount));
	}

	private String signed(BigDecimal amount, int scale) {
		if (Objects.isNull(amount)) {
			return "—";
		}
		// The sign follows the rounded figure, so -0.001 never prints as "-€0.00".
		BigDecimal rounded = amount.setScale(scale, RoundingMode.HALF_UP);
		return (rounded.signum() < 0 ? "-" : "") + currencySign() + plain(rounded.abs(), scale);
	}

	private static String plain(BigDecimal amount, int scale) {
		return String.format(Locale.ROOT, "%,." + scale + "f", amount.setScale(scale, RoundingMode.HALF_UP));
	}

	/** Four places only while the figure still reads below one unit once rounded to them. */
	private static int priceScale(BigDecimal amount) {
		BigDecimal rounded = amount.abs().setScale(FINE_SCALE, RoundingMode.HALF_UP);
		return rounded.signum() != 0 && rounded.compareTo(BigDecimal.ONE) < 0 ? FINE_SCALE : 2;
	}

	/**
	 * The rule that fired, as the signal row states it: "sell rule +20% · line €74.87".
	 *
	 * <p>Empty when the verdict carries no line, so a row never prints half a rule.
	 */
	public String ruleFor(Verdict verdict) {
		boolean sell = verdict.action() == Action.SELL;
		BigDecimal percent = sell ? verdict.sellPercent() : verdict.buyPercent();
		BigDecimal line = sell ? verdict.sellAt() : verdict.buyAt();
		if (Objects.isNull(percent) || Objects.isNull(line)) {
			return "";
		}
		String rule = percent.stripTrailingZeros().toPlainString();
		return (sell ? "sell rule " : "buy rule ") + (percent.signum() > 0 ? "+" : "") + rule
				+ "% · line " + price(line);
	}

	public boolean hasWatchlist() {
		return !this.watchlist.isEmpty();
	}

	/** Never null, so the template never guards — an unknown instrument answers with dashes. */
	public InstrumentPrices pricesFor(String isin) {
		return this.prices.getOrDefault(isin, InstrumentPrices.NONE);
	}

	/**
	 * Held and watched names whose price gapped today for a reason taken to be real.
	 *
	 * <p>Surfaced because nothing else in the brief can see an overnight move: verdicts measure
	 * against a cost basis and watch bands against their own anchor, not against yesterday.
	 */
	public List<String> shocked() {
		List<String> names = new ArrayList<>();
		this.holdings.stream()
				.filter(verdict -> pricesFor(verdict.isin()).shocked())
				.forEach(verdict -> names.add(verdict.name()));
		this.watchlist.stream()
				.filter(item -> pricesFor(item.isin()).shocked())
				.forEach(item -> names.add(item.name()));
		return List.copyOf(names);
	}

	public boolean hasShocks() {
		return !shocked().isEmpty();
	}

	/**
	 * The windows this brief shows, in order, as configuration named them.
	 *
	 * <p>Carried on the report rather than read from an enum: which spans exist is a setting, and
	 * a rendered brief has to keep meaning what it meant on the day it was written even if the
	 * configuration changes afterwards.
	 */
	public List<PriceWindow> windows() {
		return this.windows;
	}

	/** Whether a column starts visible, as the brief's settings say. */
	public boolean isDefaultColumn(String key) {
		return this.defaultColumns.contains(key);
	}

	/**
	 * Holdings ordered by profit, best first.
	 *
	 * <p>A holding with no cost basis has no percentage and sorts last — not as zero, which would
	 * file it among the flat ones and claim something nobody measured.
	 */
	public List<Verdict> holdingsByProfit() {
		List<Verdict> ordered = new ArrayList<>(this.holdings);
		ordered.sort(Comparator
				.comparing((Verdict verdict) -> Objects.isNull(verdict.profitLossPercent()))
				.thenComparing(verdict -> Objects.isNull(verdict.profitLossPercent())
						? BigDecimal.ZERO : verdict.profitLossPercent(),
						Comparator.reverseOrder()));
		return List.copyOf(ordered);
	}

	/**
	 * The watchlist in alphabetical order.
	 *
	 * <p>A watched name has no position, so there is no figure that ranks it — the reason to look
	 * one up is that you already know which one you want.
	 */
	public List<WatchItem> watchlistByName() {
		List<WatchItem> ordered = new ArrayList<>(this.watchlist);
		ordered.sort(Comparator.comparing(item -> Objects.isNull(item.name()) ? "" : item.name(),
				String.CASE_INSENSITIVE_ORDER));
		return List.copyOf(ordered);
	}

	/**
	 * The currency as a sign where one is known, and as its code where it is not — the same rule
	 * the realized report applies, so the two pages spell money the same way.
	 */
	public String currencySign() {
		return switch (Objects.isNull(this.currency) ? "" : this.currency.toUpperCase(Locale.ROOT)) {
			case "EUR" -> "€";
			case "USD" -> "$";
			case "GBP" -> "£";
			default -> this.currency;
		};
	}

	public boolean hasIssues() {
		return !this.issues.isEmpty();
	}

	public boolean hasActionable() {
		return !this.actionable.isEmpty();
	}

	/**
	 * The dates to list: the server's, already merged with research, when a calendar was read;
	 * otherwise the researched dates alone.
	 */
	public List<UpcomingEarnings> upcomingEarnings() {
		if (hasCalendar()) {
			return this.calendar;
		}
		List<UpcomingEarnings> rows = new ArrayList<>();
		for (Verdict holding : this.holdings) {
			ReportFindings.InstrumentFindings found = findingsFor(holding.isin());
			if (Objects.nonNull(found) && Objects.nonNull(found.nextEarnings())) {
				rows.add(new UpcomingEarnings(holding.isin(), holding.name(), found.nextEarnings(),
						ReportTime.UNKNOWN, true));
			}
		}
		return UpcomingEarnings.soonestFirst(rows);
	}

	/** Said in words when the calendar was read in full and nothing falls in the window. */
	public boolean isQuietWindow() {
		return hasCalendar() && this.calendar.isEmpty() && Objects.isNull(this.calendarCaveat);
	}

	/** Whether a stored calendar was read, so an empty list can be stated as a quiet window. */
	public boolean hasCalendar() {
		return Objects.nonNull(this.calendarDays);
	}

	/** Whether today's move can be stated at all. */
	public boolean hasDayChange() {
		return Objects.nonNull(this.dayChangeAbsolute);
	}

	/** "researched 21.12.2026 16:30 · 24 holdings": the figures are read as the page opens, the research was not. */
	public String dateline() {
		String holdings = "%d holdings".formatted(this.holdings.size());
		return Objects.isNull(this.researchedAt) ? holdings
				: "researched %s %02d:%02d · %s".formatted(ReportStamps.day(this.researchedAt.toLocalDate()),
						this.researchedAt.getHour(), this.researchedAt.getMinute(), holdings);
	}

	public ReportFindings.InstrumentFindings findingsFor(String isin) {
		return this.findings.forIsin(isin);
	}
}
