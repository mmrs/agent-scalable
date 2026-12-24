package capital.scalable.agent.income;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.income.model.IncomeKind;
import capital.scalable.agent.income.model.ObservedIncome;
import capital.scalable.agent.income.repository.IncomeHistoryDocumentRepository;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.income.repository.MongoIncomeHistoryRepository;
import capital.scalable.agent.reports.model.PnlReport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Same stored records, same report — whatever order they were written in.
 *
 * <p>The guarantee does not come from the aggregation: the tables group in insertion order and the
 * instrument table sorts on net alone.
 *
 * <p>It holds because the store reads back in one fixed order — event time, then transaction id —
 * and {@code List.sort} is stable. Two implementation facts, neither stated by the comparator,
 * which is exactly why they are worth pinning.
 *
 * <p>The feed itself is not ordered (pages are not newest-first), so write order genuinely varies
 * in production between a warm tick, a deep reconciliation and a backfill.
 */
class IncomeReportIsDeterministicTest {

	private static final String DATABASE = "agent_income_determinism_test";

	private static MongoTestSupport.Handle mongo;

	private static IncomeHistoryRepository income;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		income = new MongoIncomeHistoryRepository(
				mongo.repository(IncomeHistoryDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.emptyDatabase();
	}

	private static ObservedIncome one(String id, String when, IncomeKind kind, String isin,
			String name, String amount) {
		return new ObservedIncome(id, LocalDateTime.parse(when), kind, "SETTLED", isin, name, "EUR",
				new BigDecimal(amount));
	}

	/**
	 * Deliberately contains a tie: Alpha and Beta net exactly 10.00 each, which is the case the
	 * instrument table's comparator does not break.
	 */
	private static List<ObservedIncome> records() {
		return new ArrayList<>(List.of(
				one("d1", "2026-07-02T00:00:00", IncomeKind.DISTRIBUTION, "US1", "Alpha", "6.00"),
				one("d2", "2026-03-14T00:00:00", IncomeKind.DISTRIBUTION, "US1", "Alpha", "4.00"),
				one("d3", "2026-05-05T00:00:00", IncomeKind.DISTRIBUTION, "US2", "Beta", "10.00"),
				one("d4", "2025-07-04T00:00:00", IncomeKind.DISTRIBUTION, "US3", "Gamma", "3.96"),
				one("i1", "2026-04-01T00:00:00", IncomeKind.INTEREST, null, "", "3.39"),
				one("i2", "2025-10-01T00:00:00", IncomeKind.INTEREST, null, "", "1.10"),
				one("t1", "2025-12-01T00:00:00", IncomeKind.TAX, "US4", "US4", "-0.13"),
				one("r1", "2025-10-27T00:00:00", IncomeKind.TAX_RETURN, null, "", "12.65")));
	}

	/** The report built from whatever the store currently holds. */
	private static PnlReport reportFromStore() {
		return new PnlReport(LocalDate.of(2026, 8, 24), null, "EUR", SessionMode.READ_ONLY,
				"MONITOR", List.of(), List.of(), BigDecimal.ZERO, income.all(), 0);
	}

	private static PnlReport writtenInOrder(List<ObservedIncome> order) {
		mongo.emptyDatabase();
		// One at a time, so the write order is genuinely the order given rather than one batch
		// the driver may reorder internally.
		order.forEach(record -> income.cache(List.of(record), Instant.parse("2026-08-24T00:00:00Z")));
		return reportFromStore();
	}

	@Test
	@DisplayName("write order does not change a single figure or row")
	void writeOrderDoesNotChangeTheReport() {
		List<ObservedIncome> forward = records();
		List<ObservedIncome> backward = new ArrayList<>(forward);
		Collections.reverse(backward);
		// A fixed shuffle, not a random one: a test that fails one run in six is worse than none,
		// and Math.random would also be a second source of variation in a determinism test.
		List<ObservedIncome> mixed = new ArrayList<>(List.of(forward.get(4), forward.get(7),
				forward.get(2), forward.get(0), forward.get(6), forward.get(3), forward.get(5),
				forward.get(1)));

		PnlReport first = writtenInOrder(forward);
		PnlReport second = writtenInOrder(backward);
		PnlReport third = writtenInOrder(mixed);

		// Records, so equality is value equality over every column of every row.
		assertThat(second.incomeByInstrument()).isEqualTo(first.incomeByInstrument());
		assertThat(third.incomeByInstrument()).isEqualTo(first.incomeByInstrument());
		assertThat(second.incomeWithoutInstrument()).isEqualTo(first.incomeWithoutInstrument());
		assertThat(third.incomeWithoutInstrument()).isEqualTo(first.incomeWithoutInstrument());
		assertThat(second.incomeByYear()).isEqualTo(first.incomeByYear());
		assertThat(third.incomeByYear()).isEqualTo(first.incomeByYear());
		assertThat(second.incomeNet()).isEqualByComparingTo(first.incomeNet());
		assertThat(third.incomeNet()).isEqualByComparingTo(first.incomeNet());
		assertThat(second.dateline()).isEqualTo(first.dateline());
		assertThat(third.dateline()).isEqualTo(first.dateline());
	}

	@Test
	@DisplayName("a tie on net resolves the same way every time, not by whichever arrived first")
	void tiesAreStable() {
		// Alpha and Beta both net 10.00. Nothing in the comparator separates them, so the order
		// comes from the store's read order — Alpha's earliest record predates Beta's.
		List<ObservedIncome> backward = new ArrayList<>(records());
		Collections.reverse(backward);

		PnlReport forwardReport = writtenInOrder(records());
		PnlReport backwardReport = writtenInOrder(backward);

		assertThat(forwardReport.incomeByInstrument())
				.extracting(PnlReport.IncomeByInstrument::name)
				.containsExactly("Alpha", "Beta", "Gamma");
		assertThat(backwardReport.incomeByInstrument())
				.extracting(PnlReport.IncomeByInstrument::name)
				.as("a tie must not be broken by which record was written first")
				.containsExactly("Alpha", "Beta", "Gamma");
	}
}
