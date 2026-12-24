package capital.scalable.agent.ingest.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.income.model.IncomeKind;
import capital.scalable.agent.income.model.ObservedIncome;
import capital.scalable.agent.income.repository.IncomeHistoryDocumentRepository;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.income.repository.MongoIncomeHistoryRepository;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the detail record adds, and what it must refuse to add.
 *
 * <p>The refusals are the point. An income record enriched with nothing would report unknown
 * withholding as a measured zero, and once stamped, no later reader can tell the two apart.
 */
class IncomeEnrichmentServiceTest {

	private static final String DATABASE = "agent_income_enrichment_test";

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"),
			List.of("broker transactions", "broker transaction details"));

	private static final Clock CLOCK =
			Clock.fixed(Instant.parse("2026-08-23T12:00:00Z"), ZoneOffset.UTC);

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

	private static ScClient client(Path dir, String stdout) throws IOException {
		Path file = dir.resolve("sc");
		Files.writeString(file, "#!/bin/sh\necho x >> '" + dir.resolve("calls") + "'\n"
				+ "cat <<'JSON'\n" + stdout + "\nJSON\nexit 0\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		return ScClient.live(file.toString(), GUARD, Duration.ofSeconds(5));
	}

	private static long calls(Path dir) throws IOException {
		Path counter = dir.resolve("calls");
		return Files.exists(counter) ? Files.readAllLines(counter).size() : 0;
	}

	private static final String DETAIL = """
			{"ok": true, "command": "broker.transaction.details", "data": {"result": {
			  "cash": {"amount": 9.95, "cash_transaction_type": "DISTRIBUTION",
			           "tax_details": {"gross_amount": 12.07, "tax_amount": 2.12}},
			  "type": "CASH_TRANSACTION"}}}
			""";

	private static void cache(String... ids) {
		for (String id : ids) {
			income.cache(List.of(new ObservedIncome(id, LocalDateTime.parse("2026-08-03T00:00:00"),
					IncomeKind.DISTRIBUTION, "SETTLED", "CNE100000296", "BYD Co H", "EUR",
					new BigDecimal("9.95"))), Instant.parse("2026-08-03T00:00:00Z"));
		}
	}

	private static IncomeEnrichmentService service() {
		return new IncomeEnrichmentService(income, CLOCK);
	}

	@Test
	@DisplayName("the detail record's gross and withheld figures are stored as reported")
	void storesGrossAndWithheld(@TempDir Path dir) throws IOException {
		cache("CASH_1");

		assertThat(service().enrich(client(dir, DETAIL), 5)).isEqualTo(1);

		assertThat(income.all()).singleElement().satisfies(stored -> {
			assertThat(stored.grossAmount()).isEqualByComparingTo(new BigDecimal("12.07"));
			assertThat(stored.taxAmount()).isEqualByComparingTo(new BigDecimal("2.12"));
			// Net is not stored: it is the amount the broker credited, and 12.07 - 2.12 = 9.95
			// has to hold without anything here computing it.
			assertThat(stored.observed().amount()).isEqualByComparingTo(new BigDecimal("9.95"));
			assertThat(stored.enriched()).isTrue();
		});
	}

	@Test
	@DisplayName("a failed detail fetch loses the enrichment, never the record")
	void failureKeepsTheRecord(@TempDir Path dir) throws IOException {
		cache("CASH_1");
		Path file = dir.resolve("sc");
		Files.writeString(file, "#!/bin/sh\nexit 1\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));

		assertThat(service().enrich(ScClient.live(file.toString(), GUARD, Duration.ofSeconds(5)), 5))
				.isZero();

		assertThat(income.all()).singleElement().satisfies(stored -> {
			assertThat(stored.enriched()).isFalse();
			assertThat(stored.grossAmount())
					.as("absent, not zero — the payment happened, the figure was not obtained")
					.isNull();
		});
	}

	@Test
	@DisplayName("an explicit null tax block means nothing was withheld, not a missing figure")
	void nullTaxDetailsMeansNoWithholding(@TempDir Path dir) throws IOException {
		// The real shape of a payment under the tax-free allowance: a complete cash section and
		// "tax_details": null. Refusing it re-asks for ever — the block is never going to arrive.
		cache("CASH_1");
		String noTaxes = """
				{"ok": true, "command": "broker.transaction.details", "data": {"result": {
				  "cash": {"amount": 3.12, "cash_transaction_type": "INTEREST",
				           "description": null, "tax_details": null},
				  "detail_type": "cash", "type": "CASH_TRANSACTION"}}}
				""";

		assertThat(service().enrich(client(dir, noTaxes), 5)).isEqualTo(1);

		assertThat(income.all()).singleElement().satisfies(stored -> {
			assertThat(stored.enriched()).isTrue();
			assertThat(stored.taxAmount())
					.as("asked and none is a known figure, unlike never-asked")
					.isEqualByComparingTo(BigDecimal.ZERO);
			assertThat(stored.grossAmount())
					.as("nothing was taken, so gross is the net the broker credited")
					.isEqualByComparingTo(new BigDecimal("3.12"));
		});
	}

	@Test
	@DisplayName("a detail record with no cash section at all is refused rather than stamped")
	void missingCashSectionIsRefused(@TempDir Path dir) throws IOException {
		cache("CASH_1");
		String noCash = """
				{"ok": true, "command": "broker.transaction.details", "data": {"result": {
				  "detail_type": "cash", "type": "CASH_TRANSACTION"}}}
				""";

		assertThat(service().enrich(client(dir, noCash), 5)).isZero();

		// Nothing was itemised here, so nothing is known. Stamping it would turn "not stated"
		// into "stated as zero" the moment the report reads it.
		assertThat(income.all()).singleElement()
				.satisfies(stored -> assertThat(stored.enriched()).isFalse());
	}

	@Test
	@DisplayName("figures written as strings are read, as the trade path reads them")
	void textFiguresAreRead(@TempDir Path dir) throws IOException {
		cache("CASH_1");

		assertThat(service().enrich(client(dir, DETAIL.replace("12.07", "\"12.07\"")
				.replace("2.12", "\"2.12\"")), 5)).isOne();
		assertThat(income.all()).singleElement()
				.satisfies(stored -> assertThat(stored.taxAmount()).isEqualByComparingTo("2.12"));
	}

	@Test
	@DisplayName("a tax block missing its tax amount is incomplete, not zero withheld")
	void halfATaxBlockIsRefused(@TempDir Path dir) throws IOException {
		cache("CASH_1");
		String noTaxAmount = """
				{"ok": true, "command": "broker.transaction.details", "data": {"result": {
				  "cash": {"amount": 9.95, "cash_transaction_type": "DISTRIBUTION",
				           "tax_details": {"gross_amount": 12.07}},
				  "type": "CASH_TRANSACTION"}}}
				""";

		assertThat(service().enrich(client(dir, noTaxAmount), 5)).isZero();

		// Stamped, the report would count the record as covered and print 0.00 withheld — a claim
		// the broker did not make, and one that cannot afterwards be told apart from a payment
		// genuinely under the tax-free allowance.
		assertThat(income.all()).singleElement().satisfies(stored -> {
			assertThat(stored.enriched()).isFalse();
			assertThat(stored.taxAmount()).isNull();
			assertThat(stored.grossAmount())
					.as("half a block stores nothing: the record stays retryable")
					.isNull();
		});
	}

	@Test
	@DisplayName("a missing gross is never computed from the net")
	void missingGrossIsRefused(@TempDir Path dir) throws IOException {
		cache("CASH_1");
		String noGross = """
				{"ok": true, "command": "broker.transaction.details", "data": {"result": {
				  "cash": {"amount": 9.95, "cash_transaction_type": "DISTRIBUTION",
				           "tax_details": {"tax_amount": 2.12}},
				  "type": "CASH_TRANSACTION"}}}
				""";

		assertThat(service().enrich(client(dir, noGross), 5)).isZero();

		assertThat(income.all()).singleElement().satisfies(stored -> {
			assertThat(stored.grossAmount())
					.as("9.95 + 2.12 would be arithmetic on a figure the broker did not state")
					.isNull();
			assertThat(stored.enriched()).isFalse();
		});
	}

	@Test
	@DisplayName("the slots handed in are a ceiling, not a suggestion")
	void slotsBoundTheCalls(@TempDir Path dir) throws IOException {
		cache("CASH_1", "CASH_2", "CASH_3", "CASH_4", "CASH_5");

		assertThat(service().enrich(client(dir, DETAIL), 2)).isEqualTo(2);

		assertThat(calls(dir))
				.as("two slots, two detail reads — the rest wait for the next tick")
				.isEqualTo(2);
	}

	@Test
	@DisplayName("no slots left means income waits, rather than raising the tick's spend")
	void noSlotsMeansNoCalls(@TempDir Path dir) throws IOException {
		cache("CASH_1");

		// What a tick looks like when the sales used the whole budget. Income must not treat that
		// as its own fresh allowance.
		assertThat(service().enrich(client(dir, DETAIL), 0)).isZero();

		assertThat(calls(dir)).isZero();
		assertThat(income.all()).singleElement()
				.satisfies(stored -> assertThat(stored.enriched()).isFalse());
	}

	@Test
	@DisplayName("a kind the broker cannot itemise is never asked about")
	void taxBookingsAreNeverFetched(@TempDir Path dir) throws IOException {
		// A standalone TAX or TAX_RETURN *is* the tax: its detail record carries no tax_details
		// and never will. Sending it would fail every time, spend a call after every restart, and
		// hold coverage permanently short.
		income.cache(List.of(new ObservedIncome("CASH_TAX",
				LocalDateTime.parse("2025-12-01T00:00:00"), IncomeKind.TAX, "SETTLED",
				"US6837121457", "Tax", "EUR", new BigDecimal("-0.13"))),
				Instant.parse("2025-12-01T00:00:00Z"));
		income.cache(List.of(new ObservedIncome("CASH_REFUND",
				LocalDateTime.parse("2025-10-27T00:00:00"), IncomeKind.TAX_RETURN, "SETTLED", null,
				"", "EUR", new BigDecimal("12.65"))),
				Instant.parse("2025-10-27T00:00:00Z"));

		assertThat(service().enrich(client(dir, DETAIL), 5)).isZero();

		assertThat(calls(dir))
				.as("nothing to ask about, so nothing is asked")
				.isZero();
	}

	@Test
	@DisplayName("a permanently failing record does not hold a slot on every tick")
	void aFailingRecordIsSkipped(@TempDir Path dir) throws IOException {
		cache("CASH_1");
		// CASH_1 is oldest, so without the skip list it takes the single slot for ever and
		// CASH_2 is never reached.
		income.cache(List.of(new ObservedIncome("CASH_2",
				LocalDateTime.parse("2026-08-04T00:00:00"), IncomeKind.INTEREST, "SETTLED", null,
				"", "EUR", new BigDecimal("3.39"))), Instant.parse("2026-08-04T00:00:00Z"));
		String badThenGood = """
				{"ok": true, "command": "broker.transaction.details", "data": {"result": {
				  "cash": {"amount": 9.95, "cash_transaction_type": "DISTRIBUTION"},
				  "type": "CASH_TRANSACTION"}}}
				""";
		IncomeEnrichmentService service = service();

		service.enrich(client(dir, badThenGood), 1);
		service.enrich(client(dir, DETAIL), 1);

		assertThat(income.all())
				.filteredOn(stored -> "CASH_2".equals(stored.observed().txId()))
				.singleElement()
				.satisfies(stored -> assertThat(stored.enriched())
						.as("the second tick reached past the failing record")
						.isTrue());
	}
}
