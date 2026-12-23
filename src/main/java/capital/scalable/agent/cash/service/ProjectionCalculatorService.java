package capital.scalable.agent.cash.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.function.Supplier;

import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.config.ProjectionProperties;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.config.Recomputed;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Net contribution, the money-weighted return and the projection, from inputs it is handed.
 *
 * <p>Pure, like {@code VerdictEngineService}: no clock, no store, no broker. The same movements,
 * total and date always produce the same answer, which is what lets the tests pin the rate.
 *
 * <p>Money stays {@code BigDecimal}; only the rate and the compounding are {@code double}, because
 * a fractional power has no exact decimal form and the result is rounded to cents either way.
 */
@Service
public class ProjectionCalculatorService {

	static final String EXTRAPOLATION_NOTICE = "An extrapolation of past cash flows at a stated "
			+ "rate — not a forecast, and not advice.";

	static final String PRE_TAX_NOTICE = "Pre-tax on unrealized gains: tax already withheld is "
			+ "reflected in the total, tax that selling today's positions would cost is not.";

	private static final double DAYS_PER_YEAR = 365.0;

	private static final double MONTHS_PER_YEAR = 12.0;

	/** Read at each projection, so changed horizons or rates apply to the next report. */
	private final Supplier<ProjectionProperties> properties;

	private final Recomputed<ProjectionProperties, List<Glob>> globs;

	private final ProjectionProperties.Solver solver;

	@Autowired
	public ProjectionCalculatorService(LiveSettings settings) {
		this(() -> settings.get(ProjectionProperties.class), ProjectionProperties.Solver.DEFAULT);
	}

	/** Fixed values, for a test. */
	public ProjectionCalculatorService(ProjectionProperties properties) {
		this(properties, ProjectionProperties.Solver.DEFAULT);
	}

	/** Fixed values and the test's own bisection bounds. */
	public ProjectionCalculatorService(ProjectionProperties properties, ProjectionProperties.Solver solver) {
		this(() -> properties, solver);
	}

	private ProjectionCalculatorService(Supplier<ProjectionProperties> properties,
			ProjectionProperties.Solver solver) {
		this.properties = properties;
		this.solver = solver;
		this.globs = new Recomputed<>(properties,
				current -> current.excludedDescriptions().stream().map(Glob::of).toList());
	}

	/** A movement left out of net contribution, with the pattern that left it out. */
	public record Exclusion(LocalDate date, CashFlowKind kind, BigDecimal amount,
			String description, String pattern) {
	}

	/**
	 * What the user paid in, on both settlement bases, after exclusions.
	 *
	 * @param historyFrom the first cached movement, or null when none is cached
	 * @param earliestTrade the first cached trade, or null when none is — the evidence for
	 *     {@code complete}, since no purchase predates the money that paid for it
	 * @param complete false when there is no history, or a trade predates its first movement
	 */
	public record Contribution(CashFlowService.Totals settled, CashFlowService.Totals allStatuses,
			LocalDate historyFrom, LocalDate earliestTrade, boolean complete,
			List<Exclusion> excluded, long foreignCurrency) {

		public Contribution {
			excluded = List.copyOf(excluded);
		}

		public boolean basesAgree() {
			return this.settled.movements() == this.allStatuses.movements()
					&& this.settled.in().compareTo(this.allStatuses.in()) == 0
					&& this.settled.out().compareTo(this.allStatuses.out()) == 0;
		}
	}

	/** The annual money-weighted rate, or the reason there is none. Never both. */
	public record Rate(Double annual, String reason) {

		static Rate of(double annual) {
			return new Rate(annual, null);
		}

		static Rate undetermined(String reason) {
			return new Rate(null, reason);
		}

		public boolean determined() {
			return Objects.nonNull(this.annual);
		}

		/** One decimal of a percent: more digits would claim a precision the history lacks. */
		public BigDecimal percent() {
			return determined() ? Basis.percent(this.annual) : null;
		}
	}

	/** Where a scenario's rate came from, so an assumed one never reads as observed. */
	public enum Basis {
		MEASURED, ZERO, CONFIGURED;

		static BigDecimal percent(double annual) {
			return BigDecimal.valueOf(annual * 100).setScale(1, RoundingMode.HALF_UP);
		}
	}

	/**
	 * One horizon's value, or the month the scenario ran out first. Never a negative value.
	 *
	 * @param depletedInMonth the first month the value reached zero, or null when it never did
	 */
	public record HorizonValue(int months, BigDecimal value, Integer depletedInMonth) {
	}

	/**
	 * One rate, projected.
	 *
	 * @param monthly the value at each month from 0 to the longest horizon; zero once depleted
	 */
	public record Scenario(Basis basis, double annualRate, List<HorizonValue> horizons,
			List<BigDecimal> monthly, Integer depletedInMonth) {

		public Scenario {
			horizons = List.copyOf(horizons);
			monthly = List.copyOf(monthly);
		}

		public BigDecimal percent() {
			return Basis.percent(this.annualRate);
		}
	}

	/**
	 * What lifetime P/L is made of, from the stores and the broker's own figures.
	 *
	 * @param realized the realized P&amp;L report's own total, from the same ledger
	 * @param unrealized the priced holdings' unrealized P/L, or null when holdings were not read
	 * @param income dividends and interest received, settled
	 * @param taxBookings standalone tax charged (negative) or refunded, outside any sale
	 * @param unmatchedSales sales no purchase accounts for, left out of {@code realized}
	 * @param unpricedHoldings holdings the broker gave no price for, or null when not read
	 */
	public record Components(BigDecimal realized, int unmatchedSales, BigDecimal unrealized,
			Integer unpricedHoldings, BigDecimal income, BigDecimal taxBookings) {
	}

	/**
	 * Lifetime P/L in parts that sum to it exactly; {@code other} is what the parts do not name.
	 *
	 * @param unavailable why the parts are not stated, or null when they are
	 */
	public record Breakdown(BigDecimal realized, BigDecimal unrealized, BigDecimal income,
			BigDecimal taxBookings, BigDecimal other, String unavailable) {

		static Breakdown unavailable(String reason) {
			return new Breakdown(null, null, null, null, null, reason);
		}
	}

	/**
	 * Everything one generation states.
	 *
	 * @param lifetime the broker total less net contribution, or null when either is not known
	 * @param breakdown lifetime P/L's parts, or null wherever lifetime P/L is
	 * @param unavailable why nothing past net contribution is stated, or null when it is
	 */
	public record Projection(LocalDate asOf, String currency, Contribution contribution,
			BigDecimal total, BigDecimal cash, BigDecimal lifetime, Breakdown breakdown, Rate rate,
			BigDecimal monthlyContribution, boolean contributionSupplied,
			List<Integer> horizons, List<Scenario> scenarios, List<String> notices,
			String unavailable) {

		public Projection {
			horizons = List.copyOf(horizons);
			scenarios = List.copyOf(scenarios);
			notices = List.copyOf(notices);
		}

		public Optional<Scenario> scenario(Basis basis) {
			return this.scenarios.stream().filter(s -> s.basis() == basis).findFirst();
		}
	}

	/**
	 * @param movements the cached movements in the account's currency, oldest first
	 * @param total the broker's own total, cash included, or null when it could not be read
	 * @param monthlyContribution added at each month's end; null assumes none
	 */
	public Projection project(LocalDate today, String currency, List<ObservedCashFlow> movements,
			long foreignCurrency, LocalDate earliestTrade, BigDecimal total, BigDecimal cash,
			BigDecimal monthlyContribution) {
		return project(today, currency, movements, foreignCurrency, earliestTrade, total, cash,
				monthlyContribution, null);
	}

	/** @param components what lifetime P/L is broken into, or null to state no breakdown */
	public Projection project(LocalDate today, String currency, List<ObservedCashFlow> movements,
			long foreignCurrency, LocalDate earliestTrade, BigDecimal total, BigDecimal cash,
			BigDecimal monthlyContribution, Components components) {
		Contribution contribution = contribution(movements, foreignCurrency, earliestTrade);
		boolean supplied = Objects.nonNull(monthlyContribution);
		BigDecimal monthly = supplied ? monthlyContribution : BigDecimal.ZERO;
		List<Integer> horizons = this.properties.get().horizonsMonths();

		if (Objects.isNull(total)) {
			String reason = "The broker did not supply the account's total value, so lifetime P/L, "
					+ "the rate and every projection are unavailable.";
			return new Projection(today, currency, contribution, null, cash, null, null,
					Rate.undetermined(reason), monthly, supplied, horizons, List.of(),
					notices(today, currency, contribution, monthly, supplied, components), reason);
		}

		BigDecimal lifetime = null;
		Rate rate;
		if (Objects.isNull(contribution.historyFrom())) {
			rate = Rate.undetermined("No cash history is held, so there is nothing to measure a "
					+ "rate against.");
		}
		else if (!contribution.complete()) {
			rate = Rate.undetermined("The cash history starts after the first trade, so the money "
					+ "paid in before it is unknown.");
		}
		else {
			lifetime = total.subtract(contribution.settled().net());
			rate = rate(rateFlows(movements), today, total);
		}

		List<Scenario> scenarios = new ArrayList<>();
		if (rate.determined()) {
			scenarios.add(scenario(Basis.MEASURED, rate.annual(), total, monthly));
		}
		scenarios.add(scenario(Basis.ZERO, 0.0, total, monthly));
		this.properties.get().scenarioRates().forEach(configured ->
				scenarios.add(scenario(Basis.CONFIGURED, configured.doubleValue(), total, monthly)));

		return new Projection(today, currency, contribution, total, cash, lifetime,
				breakdown(lifetime, components), rate, monthly, supplied, horizons, scenarios,
				notices(today, currency, contribution, monthly, supplied, components), null);
	}

	/**
	 * The parts, with the remainder named rather than spread across them: a large one says the
	 * parts are missing something, which is worth seeing.
	 */
	static Breakdown breakdown(BigDecimal lifetime, Components components) {
		if (Objects.isNull(lifetime) || Objects.isNull(components)) {
			return null;
		}
		if (Objects.isNull(components.unrealized())) {
			return Breakdown.unavailable("The open positions' result is not known, so neither is their "
					+ "part of lifetime P/L.");
		}
		BigDecimal named = components.realized().add(components.unrealized())
				.add(components.income()).add(components.taxBookings());
		return new Breakdown(components.realized(), components.unrealized(), components.income(),
				components.taxBookings(), lifetime.subtract(named), null);
	}

	/** Public so the cash flow report can name what this leaves out with this very rule. */
	public Contribution contribution(List<ObservedCashFlow> movements, long foreignCurrency,
			LocalDate earliestTrade) {
		List<Exclusion> excluded = new ArrayList<>();
		List<ObservedCashFlow> counted = new ArrayList<>();
		for (ObservedCashFlow movement : movements) {
			Optional<Glob> match = matching(movement);
			if (match.isPresent()) {
				excluded.add(new Exclusion(movement.at().toLocalDate(), movement.kind(),
						movement.amount(), movement.description(), match.get().source()));
			}
			else {
				counted.add(movement);
			}
		}
		// From every movement held, excluded or not: an excluded first deposit is still the date
		// the history reaches back to.
		LocalDate from = movements.stream()
				.map(movement -> movement.at().toLocalDate())
				.min(LocalDate::compareTo)
				.orElse(null);
		boolean complete = Objects.nonNull(from)
				&& (Objects.isNull(earliestTrade) || !earliestTrade.isBefore(from));
		return new Contribution(
				CashFlowService.totals(counted.stream().filter(CashFlowService::isSettled).toList()),
				CashFlowService.totals(counted), from, earliestTrade, complete, excluded,
				foreignCurrency);
	}

	/** The settled, counted movements — the flows the rate is measured over. */
	private List<ObservedCashFlow> rateFlows(List<ObservedCashFlow> movements) {
		return movements.stream()
				.filter(movement -> matching(movement).isEmpty())
				.filter(CashFlowService::isSettled)
				.toList();
	}

	/**
	 * The annual rate at which the flows and today's total balance, by bisection.
	 *
	 * <p>Not Newton: with deposits and withdrawals alternating, it can leap to a far root or
	 * diverge. A root that is not bracketed by the configured bounds is undetermined, not guessed.
	 */
	Rate rate(List<ObservedCashFlow> flows, LocalDate today, BigDecimal total) {
		if (flows.isEmpty()) {
			return Rate.undetermined("No settled cash movement to measure a rate over.");
		}
		LocalDate first = flows.stream().map(flow -> flow.at().toLocalDate())
				.min(LocalDate::compareTo).orElseThrow();
		if (!first.isBefore(today)) {
			return Rate.undetermined("The first cash movement is from today, so no time has passed to measure "
					+ "a rate over.");
		}
		int count = flows.size() + 1;
		double[] amounts = new double[count];
		double[] years = new double[count];
		for (int i = 0; i < flows.size(); i++) {
			ObservedCashFlow flow = flows.get(i);
			// The investor's view: a deposit leaves their pocket, a withdrawal returns to it.
			amounts[i] = flow.amount().negate().doubleValue();
			years[i] = ChronoUnit.DAYS.between(first, flow.at().toLocalDate()) / DAYS_PER_YEAR;
		}
		amounts[flows.size()] = total.doubleValue();
		years[flows.size()] = ChronoUnit.DAYS.between(first, today) / DAYS_PER_YEAR;

		ProjectionProperties.Solver solver = this.solver;
		double lower = solver.lower();
		double upper = solver.upper();
		double atLower = presentValue(amounts, years, lower);
		double atUpper = presentValue(amounts, years, upper);
		if (!Double.isFinite(atLower) || !Double.isFinite(atUpper)) {
			return Rate.undetermined("The rate could not be evaluated at the solver's bounds.");
		}
		if (atLower == 0) {
			return Rate.of(lower);
		}
		if (atUpper == 0) {
			return Rate.of(upper);
		}
		if (Math.signum(atLower) == Math.signum(atUpper)) {
			return Rate.undetermined("No annual rate between " + Basis.percent(lower) + "% and "
					+ Basis.percent(upper) + "% balances the cash flows against today's total.");
		}
		for (int i = 0; i < solver.maxIterations(); i++) {
			double middle = (lower + upper) / 2;
			double atMiddle = presentValue(amounts, years, middle);
			if (atMiddle == 0 || (upper - lower) / 2 < solver.tolerance()) {
				return Rate.of(middle);
			}
			if (Math.signum(atMiddle) == Math.signum(atLower)) {
				lower = middle;
				atLower = atMiddle;
			}
			else {
				upper = middle;
			}
		}
		return Rate.undetermined("The rate did not converge within "
				+ solver.maxIterations() + " iterations.");
	}

	private static double presentValue(double[] amounts, double[] years, double rate) {
		double sum = 0;
		for (int i = 0; i < amounts.length; i++) {
			sum += amounts[i] * Math.pow(1 + rate, -years[i]);
		}
		return sum;
	}

	/**
	 * Compounded monthly at the annual rate's monthly equivalent, contributions at month end.
	 *
	 * <p>{@code (1+R)^(1/12) − 1}, not {@code R/12}: the division overstates growth, and the
	 * error compounds with the horizon.
	 */
	Scenario scenario(Basis basis, double annualRate, BigDecimal total, BigDecimal contribution) {
		double monthlyRate = Math.pow(1 + annualRate, 1 / MONTHS_PER_YEAR) - 1;
		double start = total.doubleValue();
		double added = contribution.doubleValue();
		int longest = this.properties.get().longestHorizon();

		List<BigDecimal> monthly = new ArrayList<>(longest + 1);
		Integer depleted = null;
		double previous = start;
		for (int month = 0; month <= longest; month++) {
			double value = futureValue(start, added, monthlyRate, month);
			if (Objects.isNull(depleted) && ranOut(month, value, previous)) {
				depleted = month;
			}
			monthly.add(Objects.isNull(depleted) ? money(value) : BigDecimal.ZERO.setScale(2));
			previous = value;
		}

		List<HorizonValue> horizons = new ArrayList<>();
		for (int months : this.properties.get().horizonsMonths()) {
			boolean ranOut = Objects.nonNull(depleted) && depleted <= months;
			horizons.add(new HorizonValue(months, ranOut ? null : monthly.get(months),
					ranOut ? depleted : null));
		}
		return new Scenario(basis, annualRate, horizons, monthly, depleted);
	}

	/**
	 * Below zero, or down to zero from above. An empty account that stays empty, or that
	 * contributions fill, has not run out — month 0 is the start, not a month spent.
	 */
	static boolean ranOut(int month, double value, double previous) {
		if (month == 0) {
			return value < 0;
		}
		return value < 0 || (value == 0 && previous > 0);
	}

	/** {@code V₀(1+r)ᵗ + C·((1+r)ᵗ−1)/r}, and {@code V₀ + C·t} where r is zero. */
	static double futureValue(double start, double added, double monthlyRate, int months) {
		if (monthlyRate == 0) {
			return start + added * months;
		}
		double growth = Math.pow(1 + monthlyRate, months);
		return start * growth + added * (growth - 1) / monthlyRate;
	}

	private static BigDecimal money(double value) {
		return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
	}

	private List<String> notices(LocalDate today, String currency, Contribution contribution,
			BigDecimal monthly, boolean supplied, Components components) {
		List<String> notices = new ArrayList<>();
		notices.add(EXTRAPOLATION_NOTICE);
		notices.add(PRE_TAX_NOTICE);
		if (Objects.isNull(contribution.historyFrom())) {
			notices.add("No cash history is held.");
		}
		else {
			notices.add("Based on the cash history from " + contribution.historyFrom() + " to "
					+ today + ".");
		}
		if (Objects.nonNull(contribution.historyFrom()) && !contribution.complete()) {
			notices.add("The cash history starts " + contribution.historyFrom()
					+ ", after the first trade on " + contribution.earliestTrade()
					+ ": net contribution is incomplete, so lifetime P/L and the rate are not "
					+ "stated.");
		}
		notices.add(supplied
				? "Assumes " + monthly.setScale(2, RoundingMode.HALF_UP).toPlainString() + " "
						+ currency + " added at the end of every month."
				: "Assumes no future contribution.");
		notices.add("Scenarios: measured is the rate the cash history implies; zero and "
				+ "configured rates are assumptions.");
		if (!contribution.basesAgree()) {
			notices.add("The rate and lifetime P/L use settled movements only; the all-status "
					+ "total includes movements not yet settled. If the broker's total already "
					+ "counts one, lifetime P/L reads it as profit until it settles.");
		}
		if (Objects.nonNull(components) && Objects.nonNull(components.unpricedHoldings())
				&& components.unpricedHoldings() > 0) {
			notices.add(components.unpricedHoldings() + " holding(s) the broker gives no price "
					+ "for are left out of unrealized; whatever the total counts for them falls in "
					+ "other.");
		}
		if (Objects.nonNull(components) && components.unmatchedSales() > 0) {
			notices.add(components.unmatchedSales() + " sale(s) no purchase accounts for are left "
					+ "out of realized, as the P&L report leaves them out; their effect falls in "
					+ "other.");
		}
		if (contribution.foreignCurrency() > 0) {
			notices.add(contribution.foreignCurrency() + " movement(s) in another currency are "
					+ "left out, never converted.");
		}
		return notices;
	}

	private Optional<Glob> matching(ObservedCashFlow movement) {
		String description = Objects.isNull(movement.description()) ? ""
				: movement.description().strip();
		return this.globs.get().stream().filter(glob -> glob.matches(description)).findFirst();
	}

	/** {@code *} matches any run of characters; everything else is literal, case-insensitive. */
	record Glob(String source, Pattern pattern) {

		static Glob of(String source) {
			String regex = Arrays.stream(source.strip().split("\\*", -1))
					.map(Pattern::quote)
					.collect(Collectors.joining(".*"));
			return new Glob(source, Pattern.compile(regex,
					Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
		}

		boolean matches(String description) {
			return this.pattern.matcher(description).matches();
		}
	}
}
