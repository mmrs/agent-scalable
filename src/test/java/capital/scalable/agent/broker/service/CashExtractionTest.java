package capital.scalable.agent.broker.service;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.engine.model.Trade;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The third stream out of the one feed.
 *
 * <p>The load-bearing claim is the same one income's test makes: adding the extraction left the
 * other two streams exactly as they were. A change turning a deposit into income would move a
 * figure in a table headed "income" with nothing else noticing.
 */
class CashExtractionTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final TradeNormaliserService normaliser = new TradeNormaliserService();

	@Test
	@DisplayName("deposits and withdrawals come out of the same pages the trades do")
	void cashIsExtracted() {
		List<ObservedCashFlow> movements = harvest().cashFlows();

		assertThat(movements).extracting(ObservedCashFlow::txId)
				.containsExactlyInAnyOrder("tx-0001", "tx-9101", "tx-9102", "tx-0003");
		assertThat(movements).extracting(ObservedCashFlow::kind)
				.containsOnly(CashFlowKind.DEPOSIT, CashFlowKind.WITHDRAWAL, CashFlowKind.FEE);
	}

	@Test
	@DisplayName("a confirmed deposit is admitted, because it is money the user has already sent")
	void confirmedIsAdmitted() {
		// COMPLETED does not list `confirmed`, and must not: a confirmed trade in the FIFO ledger
		// would be an unsettled fill inside a realized total. Cash admits it on its own list.
		assertThat(harvest().cashFlows())
				.filteredOn(movement -> "CONFIRMED".equals(movement.status()))
				.extracting(ObservedCashFlow::txId)
				.containsExactly("tx-9102");
	}

	@Test
	@DisplayName("a fee is kept, as a fee and not as money the user moved")
	void feesAreNotMovements() {
		assertThat(harvest().cashFlows())
				.filteredOn(movement -> "tx-0003".equals(movement.txId()))
				.singleElement()
				.satisfies(fee -> {
					assertThat(fee.kind()).isEqualTo(CashFlowKind.FEE);
					assertThat(fee.kind().isMovement()).isFalse();
				});
	}

	@Test
	@DisplayName("a withdrawal keeps the sign the broker gave it")
	void withdrawalsKeepTheBrokersSign() {
		assertThat(harvest().cashFlows())
				.filteredOn(movement -> "tx-9101".equals(movement.txId()))
				.singleElement()
				.extracting(ObservedCashFlow::amount)
				.isEqualTo(new BigDecimal("-150.0"));
	}

	@Test
	@DisplayName("the trade and income streams are exactly what they were before cash existed")
	void theOtherStreamsAreUnchanged() {
		TradeNormaliserService.Harvest harvest = harvest();

		assertThat(this.normaliser.normalise(fixture())).hasSize(23);
		assertThat(harvest.trades()).extracting(observed -> observed.trade().kind())
				.containsOnly(Trade.Kind.BUY, Trade.Kind.SELL);
		// Six income rows, none of them a deposit: the two paths read the same records and reach
		// opposite conclusions, which is the only thing that keeps them apart.
		assertThat(harvest.income()).hasSize(6);
		assertThat(harvest.income()).extracting(income -> income.kind().name())
				.doesNotContain("DEPOSIT", "WITHDRAWAL");
	}

	@Test
	@DisplayName("a record with no currency is stored with none, not with the account's")
	void anAbsentCurrencyIsNotDefaulted() {
		// `textOr(record, CURRENCY, "EUR")` used to record an absent currency as the account's,
		// which is exactly what a guard against totalling across currencies must not do.
		JsonNode page = MAPPER.readTree("""
				{"items": [{
					"id": "tx-nocur", "type": "SECURITY_TRANSACTION", "side": "BUY",
					"status": "SETTLED", "isin": "US1", "description": "Some Corp",
					"quantity": 10, "amount": -1000,
					"last_event_datetime": "2026-09-01T10:00:00.000Z"
				}]}""");

		assertThat(this.normaliser.harvestPages(flags -> page, true).trades())
				.singleElement()
				.extracting(observed -> observed.currency())
				.isNull();
	}

	private TradeNormaliserService.Harvest harvest() {
		return this.normaliser.harvestPages(flags -> fixture(), true);
	}

	/** The node the client hands the normaliser: the envelope's {@code data.result}. */
	private static JsonNode fixture() {
		try {
			return MAPPER.readTree(
					Files.readString(Path.of("tests/fixtures/broker-transactions.json")))
					.get("data").get("result");
		}
		catch (Exception ex) {
			throw new IllegalStateException("could not read the transactions fixture", ex);
		}
	}
}
