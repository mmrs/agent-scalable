package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.repository.CashFlowDocumentRepository;
import capital.scalable.agent.cash.repository.MongoCashFlowHistoryRepository;
import capital.scalable.agent.cash.service.CashFlowService;
import capital.scalable.agent.reports.model.CashFlowReport.ByPeriod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** The report's periods, against {@code specs/cash-flow-report}, over a real cash store. */
@DisplayName("the cash flow report's periods")
class CashFlowReportTest {

	private static final String DATABASE = "agent_cash_flow_report_test";

	private static final Instant WRITTEN = Instant.parse("2026-10-17T12:00:00Z");

	private static final LocalDate TODAY = LocalDate.parse("2026-10-01");

	private static MongoTestSupport.Handle mongo;

	private static MongoCashFlowHistoryRepository cash;

	private static CashFlowService service;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		cash = new MongoCashFlowHistoryRepository(
				mongo.repository(CashFlowDocumentRepository.class));
		service = new CashFlowService(cash, "EUR");
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void wipe() {
		mongo.template().getDb().drop();
	}

	@Test
	@DisplayName("a month with nothing in it is a zero row between two active months")
	void showsAnEmptyMonth() {
		store(movement("a", CashFlowKind.DEPOSIT, "1000", "2026-07-10"),
				movement("b", CashFlowKind.WITHDRAWAL, "-200", "2026-07-20"),
				movement("c", CashFlowKind.DEPOSIT, "500", "2026-09-03"));

		List<ByPeriod> months = report().byPeriod(Granularity.MONTH);

		assertThat(months).extracting(ByPeriod::key)
				.containsExactly("2026-10", "2026-09", "2026-08", "2026-07");
		ByPeriod august = months.get(2);
		assertThat(august.in()).isEqualByComparingTo("0");
		assertThat(august.out()).isEqualByComparingTo("0");
		assertThat(august.net()).isEqualByComparingTo("0");
		assertThat(august.movements()).isZero();
		ByPeriod july = months.get(3);
		assertThat(july.in()).isEqualByComparingTo("1000");
		assertThat(july.out()).isEqualByComparingTo("-200");
		assertThat(july.net()).isEqualByComparingTo("800");
		assertThat(july.movements()).isEqualTo(2);
	}

	@Test
	@DisplayName("the cumulative carries through empty months and ends at the overall net")
	void accumulatesTheNet() {
		store(movement("a", CashFlowKind.DEPOSIT, "1000.004", "2026-07-10"),
				movement("b", CashFlowKind.WITHDRAWAL, "-200", "2026-07-20"),
				movement("c", CashFlowKind.DEPOSIT, "500.004", "2026-09-03"),
				described("d", CashFlowKind.DEPOSIT, "50", "2026-09-04", "CONFIRMED", ""));

		CashFlowReport report = report();

		assertThat(report.byPeriod(Granularity.MONTH))
				.extracting(ByPeriod::key, ByPeriod::cumulative, ByPeriod::cumulativeAll)
				.usingRecursiveFieldByFieldElementComparator()
				.containsExactly(tuple("2026-10", new BigDecimal("1300.01"), new BigDecimal("1350.01")),
						tuple("2026-09", new BigDecimal("1300.01"), new BigDecimal("1350.01")),
						tuple("2026-08", new BigDecimal("800.00"), new BigDecimal("800.00")),
						tuple("2026-07", new BigDecimal("800.00"), new BigDecimal("800.00")));
		// Summed before rounding: two rounded 0.00s would make 1300.00 here.
		assertThat(report.byPeriod(Granularity.DAY).getFirst().cumulative())
				.isEqualByComparingTo(report.overall().orElseThrow().net());
	}

	@Test
	@DisplayName("a day with nothing in it has no row")
	void skipsEmptyDays() {
		store(movement("a", CashFlowKind.DEPOSIT, "1000", "2026-09-28"),
				movement("b", CashFlowKind.DEPOSIT, "50", "2026-09-30"));

		assertThat(report().byPeriod(Granularity.DAY)).extracting(ByPeriod::key)
				.containsExactly("2026-09-30", "2026-09-28");
		assertThat(report().current(Granularity.DAY)).isEmpty();
	}

	@Test
	@DisplayName("the current month is a zero row before anything moves in it")
	void showsTheCurrentMonthEmpty() {
		store(movement("a", CashFlowKind.DEPOSIT, "1000", "2026-09-15"));

		assertThat(report().current(Granularity.MONTH)).hasValueSatisfying(month -> {
			assertThat(month.key()).isEqualTo("2026-10");
			assertThat(month.movements()).isZero();
		});
	}

	@Test
	@DisplayName("a Sunday and the Monday after it fall in two ISO weeks")
	void splitsIsoWeeks() {
		store(movement("a", CashFlowKind.DEPOSIT, "100", "2026-09-27"),
				movement("b", CashFlowKind.DEPOSIT, "200", "2026-09-28"));

		assertThat(report().byPeriod(Granularity.WEEK)).extracting(ByPeriod::key, ByPeriod::movements)
				.containsExactly(
						tuple("2026-W40", 1),
						tuple("2026-W39", 1));
	}

	@Test
	@DisplayName("a pair that cancels out is counted both ways and leaves the net unchanged")
	void countsACancellingPairBothWays() {
		store(described("in", CashFlowKind.DEPOSIT, "300.00", "2026-09-06", "SETTLED", ""),
				described("out", CashFlowKind.WITHDRAWAL, "-300.00", "2026-09-08", "SETTLED",
						"Migration Cash"));

		ByPeriod september = month("2026-09");

		assertThat(september.in()).isEqualByComparingTo("300.00");
		assertThat(september.out()).isEqualByComparingTo("-300.00");
		assertThat(september.net()).isEqualByComparingTo("0");
		assertThat(september.movements()).isEqualTo(2);
	}

	@Test
	@DisplayName("a dividend the broker filed as a deposit counts as cash in, label kept")
	void keepsTheBrokersLabel() {
		store(described("div", CashFlowKind.DEPOSIT, "6.77", "2026-09-23", "SETTLED",
				"Dividend US7475251036 (Transfer Baader Bank)"));

		CashFlowReport report = report();

		assertThat(month("2026-09").in()).isEqualByComparingTo("6.77");
		assertThat(report.movements()).extracting(ObservedCashFlow::description)
				.containsExactly("Dividend US7475251036 (Transfer Baader Bank)");
	}

	@Test
	@DisplayName("a confirmed deposit splits the bases for its period and nowhere else")
	void splitsTheBases() {
		store(movement("a", CashFlowKind.DEPOSIT, "1000", "2026-08-10"),
				described("b", CashFlowKind.DEPOSIT, "500", "2026-09-30", "CONFIRMED", ""));

		CashFlowReport report = report();

		assertThat(report.basesAgree()).isFalse();
		ByPeriod september = month("2026-09");
		assertThat(september.basesAgree()).isFalse();
		assertThat(september.in()).isEqualByComparingTo("0");
		assertThat(september.inAll()).isEqualByComparingTo("500");
		assertThat(month("2026-08").basesAgree()).isTrue();
	}

	@Test
	@DisplayName("a movement in another currency is in no total, and is counted")
	void leavesOutForeignCurrency() {
		store(movement("a", CashFlowKind.DEPOSIT, "1000", "2026-09-10"),
				new ObservedCashFlow("usd", LocalDate.parse("2026-09-11").atStartOfDay(),
						CashFlowKind.DEPOSIT, "SETTLED", "", "USD", new BigDecimal("700")));

		CashFlowReport report = report();

		assertThat(report.foreignCurrency()).isEqualTo(1);
		assertThat(month("2026-09").in()).isEqualByComparingTo("1000");
	}

	@Test
	@DisplayName("a month's figures are the ones portfolio_cash_flow gives for that month")
	void agreesWithTheTool() {
		store(movement("a", CashFlowKind.DEPOSIT, "1000", "2026-09-01"),
				movement("b", CashFlowKind.WITHDRAWAL, "-50.00", "2026-09-01"),
				movement("c", CashFlowKind.DEPOSIT, "500", "2026-09-30"),
				movement("d", CashFlowKind.DEPOSIT, "9", "2026-10-01"));

		CashFlowService.Period tool = service.between(LocalDate.parse("2026-09-01"),
				LocalDate.parse("2026-09-30"));
		ByPeriod september = month("2026-09");

		assertThat(september.in()).isEqualByComparingTo(tool.settled().in());
		assertThat(september.out()).isEqualByComparingTo(tool.settled().out());
		assertThat(september.net()).isEqualByComparingTo(tool.settled().net());
		assertThat(september.movements()).isEqualTo(tool.settled().movements());
	}

	@Test
	@DisplayName("overall is the whole history on both bases, first in the headline, no Today")
	void totalsTheWholeHistory() {
		store(movement("a", CashFlowKind.DEPOSIT, "1000", "2025-03-10"),
				movement("b", CashFlowKind.WITHDRAWAL, "-200", "2026-07-20"),
				described("c", CashFlowKind.DEPOSIT, "500", "2026-09-30", "CONFIRMED", ""));

		CashFlowReport report = report();
		ByPeriod overall = report.overall().orElseThrow();

		assertThat(overall.in()).isEqualByComparingTo("1000");
		assertThat(overall.out()).isEqualByComparingTo("-200");
		assertThat(overall.net()).isEqualByComparingTo("800");
		assertThat(overall.movements()).isEqualTo(2);
		assertThat(overall.inAll()).isEqualByComparingTo("1500");
		assertThat(overall.basesAgree()).isFalse();
		assertThat(report.headline()).extracting(CashFlowReport.Current::label)
				.containsExactly("Overall", "This week", "This month", "This year");
	}

	@Test
	@DisplayName("nothing stored is no rows at all, not a table of zeros")
	void isEmptyWithNothingStored() {
		CashFlowReport report = report();

		assertThat(report.hasMovements()).isFalse();
		assertThat(report.historyStart()).isEmpty();
		assertThat(report.overall()).isEmpty();
		for (Granularity granularity : Granularity.values()) {
			assertThat(report.byPeriod(granularity)).isEmpty();
		}
	}

	private static CashFlowReport report() {
		return new CashFlowReport(TODAY, LocalTime.of(23, 15), SessionMode.READ_ONLY, "MONITOR",
				service.sinceFirst(TODAY), null);
	}

	private static ByPeriod month(String key) {
		return report().byPeriod(Granularity.MONTH).stream()
				.filter(period -> period.key().equals(key))
				.findFirst()
				.orElseThrow();
	}

	private static void store(ObservedCashFlow... movements) {
		cash.cache(List.of(movements), WRITTEN);
	}

	private static ObservedCashFlow movement(String id, CashFlowKind kind, String amount,
			String day) {
		return described(id, kind, amount, day, "SETTLED", "a movement");
	}

	private static ObservedCashFlow described(String id, CashFlowKind kind, String amount,
			String day, String status, String description) {
		return new ObservedCashFlow(id, LocalDate.parse(day).atStartOfDay(), kind, status,
				description, "EUR", new BigDecimal(amount));
	}
}
