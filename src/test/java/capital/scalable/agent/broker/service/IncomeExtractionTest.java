package capital.scalable.agent.broker.service;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.income.model.IncomeKind;
import capital.scalable.agent.income.model.ObservedIncome;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The second stream out of the one feed.
 *
 * <p>The load-bearing claim here is not that income is extracted — it is that adding the extraction
 * left the trade stream untouched.
 *
 * <p>The feed's cash rows were being dropped. A change turning one into a trade, or a trade into
 * income, would move a realized figure with nothing else noticing.
 */
class IncomeExtractionTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final TradeNormaliserService normaliser = new TradeNormaliserService();

	private static JsonNode json(String body) {
		return MAPPER.readTree(body);
	}

	private TradeNormaliserService.Harvest harvest(String body) {
		return this.normaliser.harvestPages(flags -> json(body), true);
	}

	/**
	 * The shipped fixture's payload — the node the client hands the normaliser, which is the
	 * envelope's {@code data.result}, not the envelope itself.
	 */
	private static JsonNode fixture() {
		return MAPPER.readTree(read(Path.of("tests/fixtures/broker-transactions.json")))
				.get("data").get("result");
	}

	private static String read(Path path) {
		try {
			return Files.readString(path);
		}
		catch (Exception ex) {
			throw new IllegalStateException("could not read " + path, ex);
		}
	}

	@Test
	@DisplayName("the trade stream is exactly what it was before income existed")
	void tradesAreUnchanged() {
		// Pinned against the shipped fixture rather than a hand-built page: this is the envelope
		// every other trade test is written against, so a drift here is a drift everywhere.
		List<Trade> trades = this.normaliser.normalise(fixture());

		// 34 rows in, 23 trades out. The eleven dropped are the ones that were always dropped: a
		// PENDING sell, a CANCELLED buy, a security row with no side, and the eight cash rows.
		assertThat(trades).hasSize(23);
		assertThat(trades).extracting(Trade::kind)
				.filteredOn(Trade.Kind.SELL::equals)
				.as("five settled sales; the sixth is PENDING and has not happened")
				.hasSize(5);
	}

	@Test
	@DisplayName("the fixture's fee and deposit are cash movement, not income")
	void cashMovementIsNotIncome() {
		// Those two rows carry no cash_transaction_type at all. Reading `type` instead would make
		// both of them income — a broker fee counted as a dividend — which is what this guards.
		assertThat(harvest(fixture().toString()).income())
				.extracting(ObservedIncome::txId)
				.doesNotContain("tx-0001", "tx-0003");
	}

	@Test
	@DisplayName("the fixture's income rows are income, across kinds and years")
	void fixtureIncomeIsExtracted() {
		List<ObservedIncome> income = harvest(fixture().toString()).income();

		assertThat(income).extracting(ObservedIncome::txId)
				.containsExactlyInAnyOrder("tx-9001", "tx-9002", "tx-9003", "tx-9004", "tx-9005",
						"tx-9006");
		assertThat(income).extracting(ObservedIncome::kind)
				.contains(IncomeKind.DISTRIBUTION, IncomeKind.INTEREST, IncomeKind.TAX,
						IncomeKind.TAX_RETURN);
		assertThat(income)
				.filteredOn(one -> Objects.isNull(one.relatedIsin()))
				.as("interest and the tax refund carry no instrument; the second table exists "
						+ "for exactly these")
				.hasSize(2);
	}

	@Test
	@DisplayName("a distribution becomes income, with the instrument the broker relates it to")
	void distributionIsIncome() {
		List<ObservedIncome> income = harvest("""
				{"items": [{"id": "CASH_1", "status": "SETTLED", "type": "CASH_TRANSACTION",
				  "cash_transaction_type": "DISTRIBUTION", "description": "BYD Co H",
				  "isin": null, "related_isin": "CNE100000296", "amount": 9.95,
				  "currency": "EUR", "last_event_datetime": "2026-08-03T00:00:00.000Z"}]}
				""").income();

		assertThat(income).singleElement().satisfies(one -> {
			assertThat(one.kind()).isEqualTo(IncomeKind.DISTRIBUTION);
			assertThat(one.txId()).isEqualTo("CASH_1");
			assertThat(one.relatedIsin())
					.as("the instrument is under related_isin; `isin` is null on a cash record")
					.isEqualTo("CNE100000296");
			assertThat(one.amount()).isEqualByComparingTo(new BigDecimal("9.95"));
		});
	}

	@Test
	@DisplayName("interest is income even though it names no instrument")
	void interestIsIncomeWithoutAnInstrument() {
		List<ObservedIncome> income = harvest("""
				{"items": [{"id": "CASH_2", "status": "SETTLED", "type": "CASH_TRANSACTION",
				  "cash_transaction_type": "INTEREST", "description": null,
				  "related_isin": null, "amount": 3.39, "currency": "EUR",
				  "last_event_datetime": "2026-04-01T00:00:00.000Z"}]}
				""").income();

		// Null, not "" and not a stand-in ISIN: a guessed instrument would attribute interest to a
		// holding that never paid it, and the report groups on exactly this field.
		assertThat(income).singleElement().satisfies(one -> {
			assertThat(one.kind()).isEqualTo(IncomeKind.INTEREST);
			assertThat(one.relatedIsin()).isNull();
		});
	}

	@Test
	@DisplayName("cash movement the agent does not count as income is dropped, not renamed")
	void unknownCashTypesAreDropped() {
		List<ObservedIncome> income = harvest("""
				{"items": [
				  {"id": "C1", "status": "SETTLED", "type": "CASH_TRANSACTION",
				   "cash_transaction_type": "WITHDRAWAL", "amount": -500, "currency": "EUR",
				   "last_event_datetime": "2026-08-01T00:00:00.000Z"},
				  {"id": "C2", "status": "SETTLED", "type": "CASH_TRANSACTION",
				   "cash_transaction_type": "DEPOSIT", "amount": 500, "currency": "EUR",
				   "last_event_datetime": "2026-08-01T00:00:00.000Z"},
				  {"id": "C3", "status": "SETTLED", "type": "CASH_TRANSACTION",
				   "cash_transaction_type": "FEE", "amount": -2.99, "currency": "EUR",
				   "last_event_datetime": "2026-08-01T00:00:00.000Z"}]}
				""").income();

		assertThat(income)
				.as("an allow-list, so a withdrawal can never reach a table headed income")
				.isEmpty();
	}

	@Test
	@DisplayName("a record that yields a trade never also yields income")
	void aTradeIsNeverAlsoIncome() {
		// The discriminator is read only after the side resolves to nothing. Were it read first, a
		// row carrying both would be counted twice — once in realized gains, once in income.
		TradeNormaliserService.Harvest harvest = harvest("""
				{"items": [{"id": "T1", "status": "settled", "side": "BUY",
				  "cash_transaction_type": "DISTRIBUTION", "quantity": 1, "amount": 100,
				  "isin": "US1", "last_event_datetime": "2026-08-03T10:00:00Z"}]}
				""");

		assertThat(harvest.trades()).hasSize(1);
		assertThat(harvest.income()).isEmpty();
	}

	@Test
	@DisplayName("an unsettled distribution is not cached")
	void pendingIncomeIsNotCached() {
		assertThat(harvest("""
				{"items": [{"id": "CASH_3", "status": "PENDING", "type": "CASH_TRANSACTION",
				  "cash_transaction_type": "DISTRIBUTION", "amount": 9.95, "currency": "EUR",
				  "last_event_datetime": "2026-08-03T00:00:00.000Z"}]}
				""").income())
				.as("a booking that has not happened must not be reported as received")
				.isEmpty();
	}

	@Test
	@DisplayName("an echoed page does not double a distribution")
	void repeatedRecordsAreDeduplicated() {
		assertThat(harvest("""
				{"items": [
				  {"id": "CASH_1", "status": "SETTLED", "type": "CASH_TRANSACTION",
				   "cash_transaction_type": "DISTRIBUTION", "amount": 9.95, "currency": "EUR",
				   "last_event_datetime": "2026-08-03T00:00:00.000Z"},
				  {"id": "CASH_1", "status": "SETTLED", "type": "CASH_TRANSACTION",
				   "cash_transaction_type": "DISTRIBUTION", "amount": 9.95, "currency": "EUR",
				   "last_event_datetime": "2026-08-03T00:00:00.000Z"}]}
				""").income())
				.hasSize(1);
	}
}
