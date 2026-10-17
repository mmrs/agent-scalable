package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.service.CashFlowService;
import capital.scalable.agent.cash.service.CashFlowService.Totals;
import capital.scalable.agent.cash.service.ProjectionCalculatorService;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Exclusion;

/**
 * Money in and out of the account, per period, ready to render.
 *
 * <p>Every total is {@link CashFlowService#totals} over the movements one {@code between} call
 * returned, partitioned by {@link Granularity#keyFor} on the date that call bounds on. The page
 * adds nothing, so it cannot disagree with {@code portfolio_cash_flow}.
 *
 * @param history every stored movement from the first through the report date
 * @param contribution the projection's net contribution over the same movements, so the page
 *     can say why that figure differs from the overall net; null leaves the note out
 */
public record CashFlowReport(
		LocalDate date,
		LocalTime generatedAt,
		SessionMode sessionMode,
		String agentMode,
		CashFlowService.Period history,
		ProjectionCalculatorService.Contribution contribution) {

	/** The grouping a reader who changes nothing is looking at. */
	public static final Granularity DEFAULT_GRAIN = Granularity.MONTH;

	/**
	 * One period on both bases, rounded once here so table, chart and script read the same cents.
	 * The plain figures are the settled basis; {@code *All} include confirmed-but-unsettled.
	 *
	 * <p>{@code cumulative} is the net from the first movement through this period, summed before
	 * rounding, so the newest row's equals the overall net to the cent.
	 */
	public record ByPeriod(String key, BigDecimal in, BigDecimal out, BigDecimal net,
			BigDecimal cumulative, int movements, BigDecimal inAll, BigDecimal outAll,
			BigDecimal netAll, BigDecimal cumulativeAll, int movementsAll, boolean basesAgree) {

		/** A period that is the whole of its own history, so its cumulative is its net. */
		static ByPeriod of(String key, List<ObservedCashFlow> movements) {
			return of(key, movements, BigDecimal.ZERO, BigDecimal.ZERO);
		}

		/** @param before the unrounded settled and all-status nets of every earlier period */
		static ByPeriod of(String key, List<ObservedCashFlow> movements, BigDecimal before,
				BigDecimal beforeAll) {
			Totals all = CashFlowService.totals(movements);
			Totals settled = CashFlowService.totals(
					movements.stream().filter(CashFlowService::isSettled).toList());
			return new ByPeriod(key, rounded(settled.in()), rounded(settled.out()),
					rounded(settled.net()), rounded(before.add(settled.net())),
					settled.movements(), rounded(all.in()), rounded(all.out()),
					rounded(all.net()), rounded(beforeAll.add(all.net())), all.movements(),
					CashFlowService.agree(settled, all));
		}
	}

	public String currency() {
		return this.history.currency();
	}

	public boolean hasMovements() {
		return !this.history.movements().isEmpty();
	}

	/** The first stored movement's date, which is where every grouping's rows begin. */
	public Optional<LocalDate> historyStart() {
		return Optional.ofNullable(this.history.earliestHeld())
				.map(earliest -> earliest.toLocalDate());
	}

	/** True when no movement anywhere is unsettled, so one set of figures says everything. */
	public boolean basesAgree() {
		return this.history.basesAgree();
	}

	public long foreignCurrency() {
		return this.history.foreignCurrency();
	}

	/**
	 * Per period, most recent first. Week, month and year run unbroken from the first movement to
	 * the report date, empty periods as zero rows; a day with nothing in it has no row.
	 */
	public List<ByPeriod> byPeriod(Granularity granularity) {
		Map<String, List<ObservedCashFlow>> buckets = new LinkedHashMap<>();
		if (granularity != Granularity.DAY) {
			for (String key : keysThrough(granularity)) {
				buckets.put(key, new ArrayList<>());
			}
		}
		for (ObservedCashFlow movement : this.history.movements()) {
			buckets.computeIfAbsent(Granularity.keyFor(movement.at().toLocalDate(), granularity),
					key -> new ArrayList<>()).add(movement);
		}
		// Oldest first so the running net can be carried, then turned newest first for the reader.
		List<String> keys = new ArrayList<>(buckets.keySet());
		keys.sort(null);
		List<ByPeriod> out = new ArrayList<>();
		BigDecimal before = BigDecimal.ZERO;
		BigDecimal beforeAll = BigDecimal.ZERO;
		for (String key : keys) {
			List<ObservedCashFlow> movements = buckets.get(key);
			out.add(ByPeriod.of(key, movements, before, beforeAll));
			before = before.add(CashFlowService.totals(
					movements.stream().filter(CashFlowService::isSettled).toList()).net());
			beforeAll = beforeAll.add(CashFlowService.totals(movements).net());
		}
		return List.copyOf(out.reversed());
	}

	/** Every key from the first movement's period to the report date's, oldest first. */
	private Set<String> keysThrough(Granularity granularity) {
		Set<String> keys = new LinkedHashSet<>();
		Optional<LocalDate> start = historyStart();
		if (start.isEmpty()) {
			return keys;
		}
		for (LocalDate day = start.get(); !day.isAfter(this.date); day = day.plusDays(1)) {
			keys.add(Granularity.keyFor(day, granularity));
		}
		return keys;
	}

	/** The period the report date falls in; empty only for a day with no movement. */
	public Optional<ByPeriod> current(Granularity granularity) {
		String key = Granularity.keyFor(this.date, granularity);
		return byPeriod(granularity).stream()
				.filter(period -> period.key().equals(key))
				.findFirst();
	}

	/** The whole history and the three current periods, for the headline strip. */
	public record Current(String label, Optional<ByPeriod> period) {
	}

	/** No Today card: most days move no cash, so it would read "No movements" nearly always. */
	public List<Current> headline() {
		return List.of(
				new Current("Overall", overall()),
				new Current("This week", current(Granularity.WEEK)),
				new Current("This month", current(Granularity.MONTH)),
				new Current("This year", current(Granularity.YEAR)));
	}

	/** Every stored movement as one period; empty only when nothing is stored. */
	public Optional<ByPeriod> overall() {
		return hasMovements()
				? Optional.of(ByPeriod.of("overall", this.history.movements()))
				: Optional.empty();
	}

	/** What the projection leaves out of net contribution, oldest first; empty when nothing. */
	public List<Exclusion> excluded() {
		return Objects.isNull(this.contribution) ? List.of() : this.contribution.excluded();
	}

	/** The projection's settled net contribution, as that report states it. */
	public Optional<BigDecimal> projectionNet() {
		return Objects.isNull(this.contribution) || !hasMovements() ? Optional.empty()
				: Optional.of(rounded(this.contribution.settled().net()));
	}

	/** Overall net less the projection's: what the exclusions account for on the settled basis. */
	public Optional<BigDecimal> excludedNet() {
		return projectionNet().flatMap(projection -> overall()
				.map(all -> all.net().subtract(projection)));
	}

	/** One grouping, rendered whole — table rows and a finished chart. */
	public record Grain(String key, String label, String heading, boolean initial,
			List<ByPeriod> rows, String chart) {
	}

	/** All four groupings, each rendered, so switching between them needs no script. */
	public List<Grain> grains() {
		List<Grain> out = new ArrayList<>();
		for (Granularity granularity : Granularity.values()) {
			List<ByPeriod> rows = byPeriod(granularity);
			out.add(new Grain(granularity.key(), granularity.label(), granularity.heading(),
					granularity == DEFAULT_GRAIN, rows, chart(rows)));
		}
		return List.copyOf(out);
	}

	private static String chart(List<ByPeriod> rows) {
		return PeriodChart.flows(
				rows.stream().map(ByPeriod::key).toList(),
				rows.stream().map(ByPeriod::in).toList(),
				rows.stream().map(ByPeriod::out).toList(),
				rows.stream().map(ByPeriod::net).toList(),
				rows.stream().map(ByPeriod::cumulative).toList(),
				"Cumulative net, and cash in, cash out and net per period below it",
				"No cash movements to plot.");
	}

	/** Every grouping's rows, for the page's range filter to choose from. */
	public Map<String, List<ByPeriod>> series() {
		Map<String, List<ByPeriod>> out = new LinkedHashMap<>();
		for (Granularity granularity : Granularity.values()) {
			out.put(granularity.key(), byPeriod(granularity));
		}
		return out;
	}

	/** The movements summed, newest first, exactly as the broker labelled them. */
	public List<ObservedCashFlow> movements() {
		List<ObservedCashFlow> out = new ArrayList<>(this.history.movements());
		out.sort((left, right) -> right.at().compareTo(left.at()));
		return List.copyOf(out);
	}

	public String grainCss() {
		return Granularity.switchCss();
	}

	public String sessionBadge() {
		return this.sessionMode.label();
	}

	/** "generated 23:15 · 136 movement(s)". */
	public String dateline() {
		String when = Objects.isNull(this.generatedAt) ? ""
				: "generated %02d:%02d · ".formatted(this.generatedAt.getHour(),
						this.generatedAt.getMinute());
		return when + "%d movement(s)".formatted(this.history.movements().size());
	}

	/** The P&amp;L's rule: a sign where one is known, the code where it is not. */
	public String currencySign() {
		String currency = currency();
		return switch (Objects.isNull(currency) ? "" : currency.toUpperCase(Locale.ROOT)) {
			case "EUR" -> "€";
			case "USD" -> "$";
			case "GBP" -> "£";
			case "CHF" -> "CHF";
			default -> currency;
		};
	}

	/** "€1,000.00", or "-€200.00" for money out: the sign before the currency, never after it. */
	public String money(BigDecimal value) {
		DecimalFormat format = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ROOT));
		return (value.signum() < 0 ? "-" : "") + currencySign() + format.format(value.abs());
	}

	/** "Cash transfer in" for {@code CASH_TRANSFER_IN}: the broker's kind, readable. */
	public String kindLabel(ObservedCashFlow movement) {
		return kindLabel(movement.kind());
	}

	public String kindLabel(CashFlowKind kind) {
		String words = kind.name().toLowerCase(Locale.ROOT).replace('_', ' ');
		return Character.toUpperCase(words.charAt(0)) + words.substring(1);
	}

	private static BigDecimal rounded(BigDecimal value) {
		return value.setScale(2, RoundingMode.HALF_UP);
	}
}
