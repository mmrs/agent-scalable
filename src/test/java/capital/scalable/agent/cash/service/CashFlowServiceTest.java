package capital.scalable.agent.cash.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.repository.CashFlowHistoryRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The period arithmetic, against the requirements in {@code specs/cash-flow-tracking}.
 *
 * <p>The month is made up: settled movements and one deposit confirmed but not yet settled.
 */
@DisplayName("cash flow over a period")
class CashFlowServiceTest {

	private static final LocalDate FROM = LocalDate.parse("2026-09-01");

	private static final LocalDate TO = LocalDate.parse("2026-09-30");

	@Test
	@DisplayName("reports settled and all-status separately when an unsettled deposit is in range")
	void reportsBothBases() {
		CashFlowService service = serviceHolding(september());

		CashFlowService.Period period = service.between(FROM, TO);

		assertThat(period.allStatuses().in()).isEqualByComparingTo("3500.00");
		assertThat(period.allStatuses().out()).isEqualByComparingTo("-850");
		assertThat(period.allStatuses().net()).isEqualByComparingTo("2650");
		// The confirmed 500 is money sent and not yet cleared; the settled basis excludes it.
		assertThat(period.settled().net()).isEqualByComparingTo("2150");
		assertThat(period.basesAgree()).isFalse();
	}

	@Test
	@DisplayName("says the bases agree when every movement in the period has settled")
	void basesAgreeWhenAllSettled() {
		CashFlowService service = serviceHolding(september().stream()
				.filter(movement -> "SETTLED".equals(movement.status()))
				.toList());

		CashFlowService.Period period = service.between(FROM, TO);

		assertThat(period.basesAgree()).isTrue();
		assertThat(period.settled().net()).isEqualByComparingTo(period.allStatuses().net());
	}

	@Test
	@DisplayName("flags a period beginning before the stored history rather than totalling part")
	void flagsPartialHistory() {
		CashFlowService service = serviceHolding(september(),
				LocalDateTime.parse("2026-09-14T00:00:00"));

		CashFlowService.Period period = service.between(FROM, TO);

		assertThat(period.coversWholePeriod()).isFalse();
		assertThat(period.earliestHeld().toLocalDate()).isEqualTo(LocalDate.parse("2026-09-14"));
	}

	@Test
	@DisplayName("covers the period when the history reaches back past its first day")
	void coversWhenHistoryReachesBack() {
		CashFlowService service = serviceHolding(september(),
				LocalDateTime.parse("2022-07-28T00:00:00"));

		assertThat(service.between(FROM, TO).coversWholePeriod()).isTrue();
	}

	@Test
	@DisplayName("a withdrawal keeps the broker's sign, so the net is a sum not a subtraction")
	void withdrawalsKeepTheirSign() {
		CashFlowService service = serviceHolding(List.of(
				movement("in", CashFlowKind.DEPOSIT, "1000", "SETTLED", "2026-09-02"),
				movement("out", CashFlowKind.WITHDRAWAL, "-250", "SETTLED", "2026-09-03")));

		CashFlowService.Period period = service.between(FROM, TO);

		assertThat(period.allStatuses().out()).isEqualByComparingTo("-250");
		assertThat(period.allStatuses().net()).isEqualByComparingTo("750");
	}

	@Test
	@DisplayName("an empty period totals zero rather than reporting nothing")
	void emptyPeriodTotalsZero() {
		CashFlowService service = serviceHolding(List.of());

		CashFlowService.Period period = service.between(FROM, TO);

		assertThat(period.allStatuses().net()).isEqualByComparingTo("0");
		assertThat(period.allStatuses().movements()).isZero();
		assertThat(period.coversWholePeriod())
				.as("a store holding nothing cannot claim to cover the period")
				.isFalse();
	}

	@Test
	@DisplayName("equal nets are not agreement when the bases hold different movements")
	void equalNetsAreNotAgreement() {
		// A confirmed +1000 and a confirmed -1000 leave the nets equal while the settled basis
		// holds neither. Comparing nets alone told the user unsettled money had cleared.
		CashFlowService service = serviceHolding(List.of(
				movementWith("tx-in", CashFlowKind.DEPOSIT, "1000", "CONFIRMED", "2026-09-02"),
				movementWith("tx-out", CashFlowKind.WITHDRAWAL, "-1000", "CONFIRMED", "2026-09-03")));

		CashFlowService.Period period = service.between(FROM, TO);

		assertThat(period.settled().net()).isEqualByComparingTo(period.allStatuses().net());
		assertThat(period.basesAgree())
				.as("the settled basis holds neither movement; the nets agreeing is a coincidence")
				.isFalse();
	}

	@Test
	@DisplayName("every terminal status counts as settled, not just the word settled")
	void everyTerminalStatusIsSettled() {
		// The normaliser admits six spellings. Matching one here reported a COMPLETED movement
		// as money still in flight, forever.
		CashFlowService service = serviceHolding(List.of(
				movementWith("tx-a", CashFlowKind.DEPOSIT, "100", "COMPLETED", "2026-09-02"),
				movementWith("tx-b", CashFlowKind.DEPOSIT, "100", "EXECUTED", "2026-09-03"),
				movementWith("tx-c", CashFlowKind.DEPOSIT, "100", "done", "2026-09-04")));

		CashFlowService.Period period = service.between(FROM, TO);

		assertThat(period.settled().net()).isEqualByComparingTo("300");
		assertThat(period.basesAgree()).isTrue();
	}

	@Test
	@DisplayName("confirmed is the one admitted status that is not settled")
	void confirmedIsNotSettled() {
		CashFlowService service = serviceHolding(List.of(
				movementWith("tx-c", CashFlowKind.DEPOSIT, "500", "CONFIRMED", "2026-09-02")));

		CashFlowService.Period period = service.between(FROM, TO);

		assertThat(period.settled().net()).isEqualByComparingTo("0");
		assertThat(period.allStatuses().net()).isEqualByComparingTo("500");
	}

	@Test
	@DisplayName("a foreign-currency movement is excluded from both totals and counted")
	void foreignMovementsAreNamedNotSummed() {
		// The rule income has had since it was built and trades gained in this change. Cash was
		// summing dollars into a euro net that prints one sign.
		CashFlowService service = serviceHolding(List.of(
				movementIn("tx-eur", "1000", "EUR"),
				movementIn("tx-usd", "9999", "USD")));

		CashFlowService.Period period = service.between(FROM, TO);

		assertThat(period.allStatuses().net()).isEqualByComparingTo("1000");
		assertThat(period.foreignCurrency()).isEqualTo(1);
		assertThat(period.currency()).isEqualTo("EUR");
	}

	@Test
	@DisplayName("a movement whose currency was never observed is kept, not treated as foreign")
	void unobservedCurrencyIsKept() {
		CashFlowService service = serviceHolding(List.of(movementIn("tx-old", "1000", null)));

		assertThat(service.between(FROM, TO).foreignCurrency()).isZero();
		assertThat(service.between(FROM, TO).allStatuses().net()).isEqualByComparingTo("1000");
	}

	@Test
	@DisplayName("fees are summed as the broker signs them, a foreign one left out")
	void feesAreSummed() {
		CashFlowHistoryRepository cash = mock(CashFlowHistoryRepository.class);
		when(cash.fees()).thenReturn(List.of(
				movement("tx-a", CashFlowKind.FEE, "-4.99", "SETTLED", "2026-08-28"),
				movement("tx-b", CashFlowKind.FEE, "-4.99", "SETTLED", "2026-09-28"),
				movementIn("tx-usd", "-9999", "USD")));

		assertThat(new CashFlowService(cash, "EUR").fees()).isEqualByComparingTo("-9.98");
	}

	private static ObservedCashFlow movementIn(String id, String amount, String currency) {
		return new ObservedCashFlow(id, LocalDate.parse("2026-09-02").atStartOfDay(),
				CashFlowKind.DEPOSIT, "SETTLED", "a movement", currency, new BigDecimal(amount));
	}

	private static ObservedCashFlow movementWith(String id, CashFlowKind kind, String amount,
			String status, String day) {
		return new ObservedCashFlow(id, LocalDate.parse(day).atStartOfDay(), kind, status,
				"a movement", "EUR", new BigDecimal(amount));
	}

	/** A month with one unsettled deposit. */
	private static List<ObservedCashFlow> september() {
		return List.of(
				movement("tx-a", CashFlowKind.DEPOSIT, "1000", "SETTLED", "2026-09-14"),
				movement("tx-b", CashFlowKind.DEPOSIT, "1000", "SETTLED", "2026-09-15"),
				movement("tx-c", CashFlowKind.DEPOSIT, "1000", "SETTLED", "2026-09-16"),
				movement("tx-d", CashFlowKind.DEPOSIT, "500", "CONFIRMED", "2026-09-16"),
				movement("tx-e", CashFlowKind.WITHDRAWAL, "-150", "SETTLED", "2026-09-16"),
				movement("tx-f", CashFlowKind.WITHDRAWAL, "-150", "SETTLED", "2026-09-10"),
				movement("tx-g", CashFlowKind.WITHDRAWAL, "-500", "SETTLED", "2026-09-09"),
				movement("tx-h", CashFlowKind.WITHDRAWAL, "-50", "SETTLED", "2026-09-01"));
	}

	private static ObservedCashFlow movement(String id, CashFlowKind kind, String amount,
			String status, String day) {
		return new ObservedCashFlow(id, LocalDate.parse(day).atStartOfDay(), kind, status,
				"a movement", "EUR", new BigDecimal(amount));
	}

	private static CashFlowService serviceHolding(List<ObservedCashFlow> movements) {
		return serviceHolding(movements, movements.isEmpty() ? null
				: LocalDateTime.parse("2022-07-28T00:00:00"));
	}

	private static CashFlowService serviceHolding(List<ObservedCashFlow> movements,
			LocalDateTime earliest) {
		CashFlowHistoryRepository cash = mock(CashFlowHistoryRepository.class);
		when(cash.between(any(), any())).thenReturn(movements);
		when(cash.earliest()).thenReturn(Optional.ofNullable(earliest));
		return new CashFlowService(cash, "EUR");
	}
}
