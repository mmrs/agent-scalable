package capital.scalable.agent.cash.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Basis;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.HorizonValue;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Projection;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Rate;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Scenario;
import capital.scalable.agent.config.ProjectionProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * The arithmetic, against the requirements in {@code specs/pnl-projection}.
 *
 * <p>Rates are chosen so the answer can be checked by hand: 1000 that is worth 1100 a year later
 * earned exactly 10%.
 */
@DisplayName("net contribution, the money-weighted rate and the projection")
class ProjectionCalculatorServiceTest {

	private static final List<String> PATTERNS =
			List.of("Dividend * (Transfer *)", "Scalable Broker PRIME*");

	private static final LocalDate YEAR_0 = LocalDate.parse("2025-01-01");

	private static final LocalDate YEAR_1 = LocalDate.parse("2026-01-01");

	private static final LocalDate YEAR_2 = LocalDate.parse("2027-01-01");

	private static ProjectionCalculatorService calculatorWith(List<BigDecimal> rates, double lower,
			double upper) {
		return new ProjectionCalculatorService(new ProjectionProperties(List.of(3, 6, 12, 24, 60), rates,
				PATTERNS), new ProjectionProperties.Solver(lower, upper, 1.0e-9, 200));
	}

	private static ProjectionCalculatorService calculator() {
		return calculatorWith(List.of(), -0.99, 10.0);
	}

	private static ObservedCashFlow deposit(LocalDate on, String amount, String description) {
		return movement(on, CashFlowKind.DEPOSIT, amount, description, "SETTLED");
	}

	private static ObservedCashFlow withdrawal(LocalDate on, String amount, String description) {
		return movement(on, CashFlowKind.WITHDRAWAL, amount, description, "SETTLED");
	}

	private static ObservedCashFlow movement(LocalDate on, CashFlowKind kind, String amount,
			String description, String status) {
		return new ObservedCashFlow("tx-" + on + "-" + amount, on.atTime(10, 0), kind, status,
				description, "EUR", new BigDecimal(amount));
	}

	private static Projection project(ProjectionCalculatorService calculator, LocalDate today,
			List<ObservedCashFlow> movements, String total, String monthly) {
		return calculator.project(today, "EUR", movements, 0, null,
				total == null ? null : new BigDecimal(total), null,
				monthly == null ? null : new BigDecimal(monthly));
	}

	@Nested
	@DisplayName("net contribution")
	class NetContribution {

		@Test
		@DisplayName("a dividend booked as a deposit is not a contribution, and is listed")
		void dividendTransferExcluded() {
			Projection projection = project(calculator(), YEAR_1, List.of(
					deposit(YEAR_0, "1000", "Sent from Revolut"),
					deposit(YEAR_0.plusMonths(6), "6.77",
							"Dividend US7475251036 (Transfer Baader Bank)")),
					"1100", null);

			assertThat(projection.contribution().totals().net()).isEqualByComparingTo("1000");
			assertThat(projection.contribution().excluded()).singleElement().satisfies(exclusion -> {
				assertThat(exclusion.amount()).isEqualByComparingTo("6.77");
				assertThat(exclusion.pattern()).isEqualTo("Dividend * (Transfer *)");
			});
		}

		@Test
		@DisplayName("a paired booking that matches a pattern is excluded on both sides")
		void pairedBookingExcluded() {
			Projection projection = project(calculator(), YEAR_1, List.of(
					deposit(YEAR_0, "1000", "Sent from Revolut"),
					deposit(YEAR_0.plusDays(30), "4.99", "Scalable Broker PRIME bis 26.02.2026"),
					withdrawal(YEAR_0.plusDays(30), "-4.99", "scalable broker prime fee")),
					"1100", null);

			assertThat(projection.contribution().totals().net()).isEqualByComparingTo("1000");
			assertThat(projection.contribution().excluded()).hasSize(2);
		}

		@Test
		@DisplayName("a history that starts after the first trade is not called complete")
		void lateHistoryIsIncomplete() {
			Projection projection = calculator().project(YEAR_1, "EUR",
					List.of(deposit(YEAR_0, "1000", "Sent from Revolut")), 0,
					YEAR_0.minusMonths(3), new BigDecimal("1100"), null, null);

			assertThat(projection.contribution().complete()).isFalse();
			assertThat(projection.contribution().historyFrom()).isEqualTo(YEAR_0);
			assertThat(projection.lifetime()).isNull();
			assertThat(projection.rate().determined()).isFalse();
			assertThat(projection.notices()).anyMatch(notice -> notice.contains("incomplete"));
		}

		@Test
		@DisplayName("lifetime P/L is the broker total less net contribution")
		void lifetimeIsTotalLessContribution() {
			Projection projection = project(calculator(), YEAR_1, List.of(
					deposit(YEAR_0, "1000", "Sent from Revolut"),
					withdrawal(YEAR_0.plusMonths(2), "-250", "Scalable Capital Broker withdrawal")),
					"900", null);

			assertThat(projection.contribution().totals().net()).isEqualByComparingTo("750");
			assertThat(projection.lifetime()).isEqualByComparingTo("150");
		}

		@Test
		@DisplayName("a withdrawal the broker has confirmed but not settled counts at once, in every figure")
		void unsettledWithdrawalCounts() {
			LocalDate today = YEAR_1.plusDays(1);
			Projection before = project(calculator(), today,
					List.of(deposit(YEAR_0, "1000", "Sent from Revolut")), "1100", null);
			Projection after = project(calculator(), today, List.of(
					deposit(YEAR_0, "1000", "Sent from Revolut"),
					movement(today, CashFlowKind.WITHDRAWAL, "-500", "Scalable Capital Broker withdrawal",
							"CONFIRMED")),
					"600", null);

			assertThat(after.contribution().totals().net()).isEqualByComparingTo("500");
			assertThat(after.lifetime()).isEqualByComparingTo(before.lifetime());
			assertThat(after.rate().annual()).isCloseTo(before.rate().annual(), within(1.0e-6));
		}
	}

	@Nested
	@DisplayName("the rate")
	class TheRate {

		@Test
		@DisplayName("1000 worth 1100 a year later is 10%")
		void oneDepositOneYear() {
			Rate rate = project(calculator(), YEAR_1,
					List.of(deposit(YEAR_0, "1000", "Sent from Revolut")), "1100", null).rate();

			assertThat(rate.annual()).isCloseTo(0.10, within(1.0e-6));
			assertThat(rate.percent()).isEqualByComparingTo("10.0");
		}

		@Test
		@DisplayName("irregular deposits are weighed by their own dates")
		void irregularDeposits() {
			// 1000 for two years and 1000 for one, both at 10%: 1210 + 1100. Nothing in between.
			Rate rate = project(calculator(), YEAR_2, List.of(
					deposit(YEAR_0, "1000", "Sent from Revolut"),
					deposit(YEAR_1, "1000", "Sent from Revolut")), "2310", null).rate();

			assertThat(rate.annual()).isCloseTo(0.10, within(1.0e-6));
		}

		@Test
		@DisplayName("a root outside the configured bounds is undetermined, not the nearer bound")
		void unbracketedIsUndetermined() {
			ProjectionCalculatorService narrow =
					calculatorWith(List.of(), 0.5, 1.0);

			Projection projection = project(narrow, YEAR_1,
					List.of(deposit(YEAR_0, "1000", "Sent from Revolut")), "1100", null);

			assertThat(projection.rate().determined()).isFalse();
			assertThat(projection.rate().reason()).contains("No annual rate between");
			assertThat(projection.scenario(Basis.MEASURED)).isEmpty();
		}

		@Test
		@DisplayName("identical inputs give the identical rate")
		void deterministic() {
			List<ObservedCashFlow> flows = List.of(
					deposit(YEAR_0, "1000", "Sent from Revolut"),
					withdrawal(YEAR_0.plusMonths(5), "-300", "Scalable Capital Broker withdrawal"),
					deposit(YEAR_0.plusMonths(9), "700", "Sent from Revolut"));

			Double first = project(calculator(), YEAR_1, flows, "1500", null).rate().annual();
			Double second = project(calculator(), YEAR_1, flows, "1500", null).rate().annual();

			assertThat(first).isNotNull().isEqualTo(second);
		}

		@Test
		@DisplayName("no cash history leaves the rate undetermined and lifetime P/L unstated")
		void noHistory() {
			Projection projection = project(calculator(), YEAR_1, List.of(), "1100", null);

			assertThat(projection.rate().determined()).isFalse();
			assertThat(projection.lifetime()).isNull();
			assertThat(projection.notices()).contains("No cash history is held.");
		}
	}

	@Nested
	@DisplayName("the projection")
	class TheProjection {

		@Test
		@DisplayName("with no contribution, each value is the total compounded at the rate alone")
		void noContribution() {
			Projection projection = project(calculator(), YEAR_2, List.of(
					deposit(YEAR_0, "1000", "Sent from Revolut"),
					deposit(YEAR_1, "1000", "Sent from Revolut")), "2310", null);

			Scenario measured = projection.scenario(Basis.MEASURED).orElseThrow();
			assertThat(value(measured, 12)).isEqualByComparingTo("2541.00");
			assertThat(projection.contributionSupplied()).isFalse();
			assertThat(projection.notices()).contains("Assumes no future contribution.");
		}

		@Test
		@DisplayName("an annual rate is compounded into a monthly one, not divided by twelve")
		void compoundedNotDivided() {
			ProjectionCalculatorService twelve = calculatorWith(List.of(new BigDecimal("0.12")), -0.99, 10.0);

			Scenario configured = project(twelve, YEAR_1, List.of(), "1000", null)
					.scenario(Basis.CONFIGURED).orElseThrow();

			// R/12 would give 1126.83 after a year; compounding gives exactly 1120.
			assertThat(value(configured, 12)).isEqualByComparingTo("1120.00");
		}

		@Test
		@DisplayName("a zero rate adds the contributions and divides by nothing")
		void zeroRate() {
			Scenario zero = project(calculator(), YEAR_1, List.of(), "1000", "100")
					.scenario(Basis.ZERO).orElseThrow();

			assertThat(value(zero, 12)).isEqualByComparingTo("2200.00");
			assertThat(value(zero, 60)).isEqualByComparingTo("7000.00");
		}

		@Test
		@DisplayName("a draining scenario reports the month it ran out, never a negative value")
		void depletion() {
			Scenario zero = project(calculator(), YEAR_1, List.of(), "1000", "-300")
					.scenario(Basis.ZERO).orElseThrow();

			assertThat(zero.depletedInMonth()).isEqualTo(4);
			assertThat(value(zero, 3)).isEqualByComparingTo("100.00");
			HorizonValue six = zero.horizons().get(1);
			assertThat(six.value()).isNull();
			assertThat(six.depletedInMonth()).isEqualTo(4);
			assertThat(zero.monthly()).allMatch(point -> point.signum() >= 0);
		}

		@Test
		@DisplayName("an empty account that contributions fill has not run out")
		void emptyAccountFilledByContributions() {
			Scenario zero = project(calculator(), YEAR_1, List.of(), "0", "500")
					.scenario(Basis.ZERO).orElseThrow();

			assertThat(zero.depletedInMonth()).isNull();
			assertThat(value(zero, 3)).isEqualByComparingTo("1500.00");
		}

		@Test
		@DisplayName("an empty account with nothing added stays at zero, not run out")
		void emptyAccountStaysEmpty() {
			Scenario zero = project(calculator(), YEAR_1, List.of(), "0", null)
					.scenario(Basis.ZERO).orElseThrow();

			assertThat(zero.depletedInMonth()).isNull();
			assertThat(value(zero, 12)).isEqualByComparingTo("0.00");
		}

		@Test
		@DisplayName("an empty account that withdrawals would take negative runs out in month 1")
		void emptyAccountDrained() {
			Scenario zero = project(calculator(), YEAR_1, List.of(), "0", "-100")
					.scenario(Basis.ZERO).orElseThrow();

			assertThat(zero.depletedInMonth()).isEqualTo(1);
			assertThat(zero.monthly()).allMatch(point -> point.signum() >= 0);
		}

		@Test
		@DisplayName("a balance drawn to exactly zero has run out that month")
		void drawnToExactlyZero() {
			Scenario zero = project(calculator(), YEAR_1, List.of(), "1000", "-250")
					.scenario(Basis.ZERO).orElseThrow();

			assertThat(zero.depletedInMonth()).isEqualTo(4);
		}

		@Test
		@DisplayName("a missing measured rate drops only that scenario")
		void missingRateDropsOnlyMeasured() {
			ProjectionCalculatorService withConfigured = calculatorWith(List.of(new BigDecimal("0.05")), -0.99, 10.0);

			Projection projection = project(withConfigured, YEAR_1, List.of(), "1000", null);

			assertThat(projection.scenarios()).extracting(Scenario::basis)
					.containsExactly(Basis.ZERO, Basis.CONFIGURED);
		}

		@Test
		@DisplayName("a missing broker total states nothing past net contribution")
		void missingTotal() {
			Projection projection = project(calculator(), YEAR_1,
					List.of(deposit(YEAR_0, "1000", "Sent from Revolut")), null, null);

			assertThat(projection.unavailable()).contains("total value");
			assertThat(projection.lifetime()).isNull();
			assertThat(projection.rate().determined()).isFalse();
			assertThat(projection.scenarios()).isEmpty();
			assertThat(projection.contribution().totals().net()).isEqualByComparingTo("1000");
		}

		@Test
		@DisplayName("every projection carries its basis")
		void carriesBasis() {
			Projection projection = project(calculator(), YEAR_1,
					List.of(deposit(YEAR_0, "1000", "Sent from Revolut")), "1100", "250");

			assertThat(projection.notices())
					.contains(ProjectionCalculatorService.EXTRAPOLATION_NOTICE,
							ProjectionCalculatorService.PRE_TAX_NOTICE,
							"Based on the cash history from 2025-01-01 to 2026-01-01.",
							"Assumes 250.00 EUR added at the end of every month.");
		}

		@Test
		@DisplayName("the chart runs month by month to the longest horizon")
		void chartPoints() {
			Scenario zero = project(calculator(), YEAR_1, List.of(), "1000", null)
					.scenario(Basis.ZERO).orElseThrow();

			assertThat(zero.monthly()).hasSize(61);
			assertThat(new ArrayList<>(zero.monthly())).allMatch(
					point -> point.compareTo(new BigDecimal("1000.00")) == 0);
		}
	}

	@Nested
	@DisplayName("the breakdown of lifetime P/L")
	class TheBreakdown {

		private static ProjectionCalculatorService.Components parts(String unrealized,
				Integer unpriced, int unmatched) {
			return new ProjectionCalculatorService.Components(new BigDecimal("300"), unmatched,
					unrealized == null ? null : new BigDecimal(unrealized), unpriced,
					new BigDecimal("12.50"), new BigDecimal("-4.25"), new BigDecimal("-4.99"));
		}

		private Projection projected(ProjectionCalculatorService.Components parts) {
			return calculator().project(YEAR_1, "EUR",
					List.of(deposit(YEAR_0, "1000", "Sent from Revolut")), 0, null,
					new BigDecimal("1100"), null, null, parts);
		}

		@Test
		@DisplayName("the parts sum to lifetime P/L exactly, the remainder named as other")
		void partsSumToLifetime() {
			ProjectionCalculatorService.Breakdown breakdown =
					projected(parts("-250", 0, 0)).breakdown();

			assertThat(breakdown.unavailable()).isNull();
			// 100 lifetime = 300 realized − 250 unrealized + 12.50 income − 4.25 tax − 4.99 fees + 46.74 other.
			assertThat(breakdown.other()).isEqualByComparingTo("46.74");
			assertThat(breakdown.realized().add(breakdown.unrealized()).add(breakdown.income())
					.add(breakdown.taxBookings()).add(breakdown.fees()).add(breakdown.other()))
					.isEqualByComparingTo(projected(parts("-250", 0, 0)).lifetime());
		}

		@Test
		@DisplayName("unread holdings leave lifetime P/L standing and the breakdown unavailable")
		void unreadHoldings() {
			Projection projection = projected(parts(null, null, 0));

			assertThat(projection.lifetime()).isEqualByComparingTo("100");
			assertThat(projection.breakdown().unavailable()).contains("is not known");
			assertThat(projection.breakdown().other()).isNull();
		}

		@Test
		@DisplayName("unpriced holdings and unmatched sales are named, since they fall in other")
		void namesWhatFallsInOther() {
			Projection projection = projected(parts("-250", 3, 2));

			assertThat(projection.notices())
					.anyMatch(notice -> notice.startsWith("3 holding(s) the broker gives no price"))
					.anyMatch(notice -> notice.startsWith("2 sale(s) no purchase accounts for"));
		}

		@Test
		@DisplayName("no lifetime P/L, no breakdown")
		void noLifetimeNoBreakdown() {
			Projection projection = calculator().project(YEAR_1, "EUR", List.of(), 0, null,
					new BigDecimal("1100"), null, null, parts("-250", 0, 0));

			assertThat(projection.lifetime()).isNull();
			assertThat(projection.breakdown()).isNull();
		}
	}

	private static BigDecimal value(Scenario scenario, int months) {
		return scenario.horizons().stream()
				.filter(horizon -> horizon.months() == months)
				.findFirst().orElseThrow().value();
	}

	@Test
	@DisplayName("an account funded today has no rate yet, rather than the solver's lower bound")
	void firstDayHasNoRate() {
		assertThat(project(calculator(), YEAR_0, List.of(deposit(YEAR_0, "1000", "Sent from Revolut")), "1000",
				null).rate().determined()).isFalse();
	}
}
