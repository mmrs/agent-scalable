package capital.scalable.agent.cash.repository;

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
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The cash store against a real database.
 *
 * <p>Written because {@code CashFlowServiceTest} mocks this repository, so what the query actually
 * matches went unasked.
 *
 * <p>The bounds below are what was wrong: cash is stamped at midnight, so a movement on the
 * period's first day sits exactly on the lower bound and the exclusive form dropped it.
 */
@DisplayName("the cash movement store in MongoDB")
class MongoCashFlowHistoryRepositoryTest {

	private static final String DATABASE = "agent_cash_flow_test";

	private static final Instant WRITTEN = Instant.parse("2026-09-17T12:00:00Z");

	private static MongoTestSupport.Handle mongo;

	private static MongoCashFlowHistoryRepository cash;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		cash = new MongoCashFlowHistoryRepository(
				mongo.repository(CashFlowDocumentRepository.class));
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
	@DisplayName("a movement on the first day of the period is inside it")
	void theFirstDayIsInsideThePeriod() {
		// Cash is stamped at midnight, so this row sits exactly on the lower bound. Spring Data's
		// derived Between renders $gt/$lt — exclusive — and dropped it.
		cash.cache(List.of(
				movement("tx-first", CashFlowKind.WITHDRAWAL, "-50.00", "2026-09-01"),
				movement("tx-mid", CashFlowKind.DEPOSIT, "1000", "2026-09-15")), WRITTEN);

		List<ObservedCashFlow> found = cash.between(
				LocalDate.parse("2026-09-01").atStartOfDay(),
				LocalDate.parse("2026-09-30").atTime(LocalTime.MAX));

		assertThat(found).extracting(ObservedCashFlow::txId)
				.containsExactly("tx-first", "tx-mid");
	}

	@Test
	@DisplayName("a movement on the last day of the period is inside it")
	void theLastDayIsInsideThePeriod() {
		cash.cache(List.of(movement("tx-last", CashFlowKind.DEPOSIT, "500", "2026-09-30")), WRITTEN);

		assertThat(cash.between(LocalDate.parse("2026-09-01").atStartOfDay(),
				LocalDate.parse("2026-09-30").atTime(LocalTime.MAX)))
				.extracting(ObservedCashFlow::txId)
				.containsExactly("tx-last");
	}

	@Test
	@DisplayName("a movement outside the period is not")
	void movementsOutsideThePeriodAreExcluded() {
		cash.cache(List.of(
				movement("tx-before", CashFlowKind.DEPOSIT, "100", "2026-08-31"),
				movement("tx-after", CashFlowKind.DEPOSIT, "100", "2026-10-01")), WRITTEN);

		assertThat(cash.between(LocalDate.parse("2026-09-01").atStartOfDay(),
				LocalDate.parse("2026-09-30").atTime(LocalTime.MAX))).isEmpty();
	}

	@Test
	@DisplayName("re-writing a movement replaces it rather than adding a second")
	void reWritingReplaces() {
		List<ObservedCashFlow> same =
				List.of(movement("tx-1", CashFlowKind.DEPOSIT, "1000", "2026-09-15"));

		cash.cache(same, WRITTEN);
		cash.cache(same, WRITTEN);

		assertThat(cash.all()).hasSize(1);
	}

	@Test
	@DisplayName("emptiness and the earliest stamp are read off the cash rows alone")
	void emptinessAndEarliest() {
		assertThat(cash.isEmpty()).isTrue();
		assertThat(cash.earliest()).isEmpty();

		cash.cache(List.of(
				movement("tx-late", CashFlowKind.DEPOSIT, "100", "2026-09-15"),
				movement("tx-early", CashFlowKind.DEPOSIT, "100", "2022-07-28")), WRITTEN);

		assertThat(cash.isEmpty()).isFalse();
		assertThat(cash.earliest()).hasValue(LocalDate.parse("2022-07-28").atStartOfDay());
	}

	@Test
	@DisplayName("a fee is stored and replaced with the window, and no movement read returns it")
	void feesStayApart() {
		ObservedCashFlow deposit = movement("tx-deposit", CashFlowKind.DEPOSIT, "4.99", "2026-09-28");
		ObservedCashFlow fee = movement("tx-fee", CashFlowKind.FEE, "-4.99", "2026-09-28");
		cash.cache(List.of(movement("tx-old", CashFlowKind.FEE, "-4.99", "2020-01-01")), WRITTEN);
		assertThat(cash.isEmpty()).isTrue();
		assertThat(cash.earliest()).isEmpty();

		cash.cache(List.of(deposit, fee), WRITTEN);

		assertThat(cash.fees()).extracting(ObservedCashFlow::txId).containsExactly("tx-old", "tx-fee");
		assertThat(cash.all()).containsExactly(deposit);
		assertThat(cash.between(LocalDate.parse("2026-09-01").atStartOfDay(),
				LocalDate.parse("2026-09-30").atTime(LocalTime.MAX))).containsExactly(deposit);

		cash.replaceWindow(LocalDate.parse("2026-09-01").atStartOfDay(), List.of(deposit), WRITTEN, id -> true);
		assertThat(cash.fees()).extracting(ObservedCashFlow::txId).containsExactly("tx-old");
	}

	@Test
	@DisplayName("an answer with no movements never empties a window that holds one")
	void anEmptyAnswerDeletesNothing() {
		cash.cache(List.of(movement("tx-only", CashFlowKind.DEPOSIT, "100", "2026-09-15")), WRITTEN);

		cash.replaceWindow(LocalDate.parse("2026-09-01").atStartOfDay(), List.of(), WRITTEN, id -> true);

		assertThat(cash.all()).hasSize(1);
	}

	@Test
	@DisplayName("a movement missing from the window is deleted only when the check says it is gone")
	void onlyWhatIsGoneIsDeleted() {
		ObservedCashFlow listed = movement("tx-listed", CashFlowKind.DEPOSIT, "100", "2026-09-15");
		cash.cache(List.of(listed, movement("tx-moved", CashFlowKind.DEPOSIT, "50", "2026-09-02")), WRITTEN);

		cash.replaceWindow(LocalDate.parse("2026-09-01").atStartOfDay(), List.of(listed), WRITTEN, id -> false);
		assertThat(cash.all()).hasSize(2);

		cash.replaceWindow(LocalDate.parse("2026-09-01").atStartOfDay(), List.of(listed), WRITTEN, id -> true);
		assertThat(cash.all()).hasSize(1);
	}

	private static ObservedCashFlow movement(String id, CashFlowKind kind, String amount,
			String day) {
		return new ObservedCashFlow(id, LocalDate.parse(day).atStartOfDay(), kind, "SETTLED",
				"a movement", "EUR", new BigDecimal(amount));
	}
}
