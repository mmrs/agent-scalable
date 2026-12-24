package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import org.bson.types.Decimal128;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.service.CashFlowService;
import capital.scalable.agent.cash.service.ProjectionCalculatorService;
import capital.scalable.agent.config.ProjectionProperties;
import capital.scalable.agent.portfolio.entity.AccountValueEntity;
import capital.scalable.agent.portfolio.entity.AccountValueEntity.Source;
import capital.scalable.agent.portfolio.repository.AccountValueRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("account value history: the trusted source per day, and contribution as of that day")
class AccountValueHistoryServiceTest {

	private static final String DATABASE = "agent_account_value_history_test";

	private static final LocalDate DAY = LocalDate.of(2026, 10, 1);

	private static MongoTestSupport.Handle mongo;

	private static AccountValueRepository repository;

	private AccountValueHistoryService history;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		repository = mongo.repository(AccountValueRepository.class);
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	private static ObservedCashFlow flow(LocalDate on, CashFlowKind kind, String amount,
			String description) {
		return new ObservedCashFlow("tx-" + on + amount, on.atTime(9, 0), kind, "SETTLED",
				description, "EUR", new BigDecimal(amount));
	}

	@BeforeEach
	void setUp() {
		mongo.emptyDatabase();
		List<ObservedCashFlow> movements = List.of(
				flow(DAY.minusDays(10), CashFlowKind.DEPOSIT, "1000", "Sent from Revolut"),
				flow(DAY.plusDays(1), CashFlowKind.DEPOSIT, "500", "Sent from Revolut"),
				// Not new money, by the projection's own rule: it must not count here either.
				flow(DAY.plusDays(1), CashFlowKind.DEPOSIT, "7", "Dividend X (Transfer Y)"));
		CashFlowService cashFlow = mock(CashFlowService.class);
		when(cashFlow.sinceFirst(any())).thenReturn(new CashFlowService.Period(DAY.minusDays(10),
				DAY.plusDays(5), "EUR", null, null, true, null, movements, 0));
		this.history = new AccountValueHistoryService(repository, cashFlow,
				new ProjectionCalculatorService(new ProjectionProperties(List.of(3), List.of(),
						List.of("Dividend * (Transfer *)"))));
	}

	private static void keep(LocalDate day, Source source, String total) {
		repository.save(new AccountValueEntity(AccountValueEntity.idOf(day.toString(), source),
				day.toString(), source, "EUR", new Decimal128(new BigDecimal(total)), null,
				Instant.EPOCH, null));
	}

	@Test
	@DisplayName("the broker's own figure wins over a rebuild, and the monitor's over a report's")
	void mostTrustedSourceWins() {
		keep(DAY, Source.RECONSTRUCTED, "900");
		keep(DAY, Source.REPORT, "950");
		keep(DAY.plusDays(1), Source.REPORT, "1400");
		keep(DAY.plusDays(1), Source.OBSERVED, "1450");

		assertThat(this.history.series("EUR", DAY.plusDays(5)))
				.extracting(AccountValueHistoryService.Point::source)
				.containsExactly(Source.REPORT, Source.OBSERVED);
	}

	@Test
	@DisplayName("lifetime P/L is each day's total less what had been paid in by that day")
	void contributionAsOfEachDay() {
		keep(DAY, Source.OBSERVED, "950");
		keep(DAY.plusDays(1), Source.OBSERVED, "1600");

		List<AccountValueHistoryService.Point> points = this.history.series("EUR", DAY.plusDays(5));

		assertThat(points.get(0).contribution()).isEqualByComparingTo("1000");
		assertThat(points.get(0).lifetime()).isEqualByComparingTo("-50");
		assertThat(points.get(1).contribution()).as("the excluded transfer is not new money")
				.isEqualByComparingTo("1500");
		assertThat(points.get(1).lifetime()).isEqualByComparingTo("100");
	}

	@Test
	@DisplayName("a day before the first movement has no contribution, and so no lifetime P/L")
	void beforeTheCashHistory() {
		keep(DAY.minusDays(20), Source.RECONSTRUCTED, "10");

		assertThat(this.history.series("EUR", DAY.plusDays(5))).singleElement()
				.satisfies(point -> assertThat(point.lifetime()).isNull());
	}

	@Test
	@DisplayName("the rebuild is measured against the reports on the days both exist")
	void comparesRebuildWithReports() {
		keep(DAY, Source.REPORT, "1000");
		keep(DAY, Source.RECONSTRUCTED, "990");
		keep(DAY.plusDays(1), Source.REPORT, "1000");
		keep(DAY.plusDays(1), Source.RECONSTRUCTED, "1030");
		keep(DAY.plusDays(2), Source.RECONSTRUCTED, "5000");

		AccountValueHistoryService.Comparison check = this.history.compare("EUR");

		assertThat(check.days()).isEqualTo(2);
		assertThat(check.meanAbsGap()).isEqualByComparingTo("20");
		assertThat(check.maxAbsGap()).isEqualByComparingTo("30");
		assertThat(check.worstDay()).isEqualTo(DAY.plusDays(1));
	}
}
