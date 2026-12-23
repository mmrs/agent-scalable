package capital.scalable.agent.broker.service;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.broker.repository.TradeHistoryRepository.TaxBreakdown;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What the backfill promises: figures come from the detail record and nowhere else, a refusal
 * ends the batch without ending the schedule, and a failed sale stays retryable instead of
 * being marked done empty.
 */
class TradeEnrichmentServiceTest {

	private static final CommandGuard GUARD = new CommandGuard(List.of(),
			List.of("broker transaction details"));

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-08-20T18:00:00Z"),
			ZoneOffset.UTC);

	private final TradeHistoryRepository history = mock(TradeHistoryRepository.class);

	@Test
	@DisplayName("a settled sale gains exactly what the detail record itemised")
	void enrichesFromTheDetailRecord() {
		// The shipped fixture answers `broker transaction details`: tax 19.51 split 18.50 + 1.01,
		// church tax and every fee reported empty.
		ScClient client = ScClient.offline(GUARD, Path.of("tests", "fixtures"));
		when(this.history.unenrichedSettledSales(5)).thenReturn(List.of("tx-0001"));

		int done = new TradeEnrichmentService(this.history, CLOCK, 5).enrich(client);

		ArgumentCaptor<TaxBreakdown> stored = ArgumentCaptor.forClass(TaxBreakdown.class);
		verify(this.history).enrich(eq("tx-0001"), stored.capture());
		assertThat(done).isEqualTo(1);
		assertThat(stored.getValue().taxTotal()).isEqualByComparingTo(new BigDecimal("19.51"));
		assertThat(stored.getValue().capitalGainsTax()).isEqualByComparingTo(new BigDecimal("18.5"));
		assertThat(stored.getValue().solidarityTax()).isEqualByComparingTo(new BigDecimal("1.01"));
		assertThat(stored.getValue().churchTax()).as("absent stays absent, never zero").isNull();
		assertThat(stored.getValue().feeTotal()).as("no fee reported means no fee stored").isNull();
		assertThat(stored.getValue().at()).isEqualTo(Instant.parse("2026-08-20T18:00:00Z"));
	}

	@Test
	@DisplayName("a trade gains the broker's own execution price, within the slots it was given")
	void pricesTrades() {
		ScClient client = ScClient.offline(GUARD, Path.of("tests", "fixtures"));
		when(this.history.unpriced(1)).thenReturn(List.of("tx-0013", "tx-0023"));
		TradeEnrichmentService service = new TradeEnrichmentService(this.history, CLOCK, 5);

		assertThat(service.priceTrades(client, 1)).isEqualTo(1);
		assertThat(service.priceTrades(client, 0)).isZero();

		verify(this.history).price("tx-0013", new BigDecimal("137.9505"), null);
		verify(this.history, never()).price(eq("tx-0023"), any(), any());
	}

	@Test
	@DisplayName("the batch is the budget: the repository is asked for exactly that many")
	void batchIsTheBudget() {
		ScClient client = ScClient.offline(GUARD, Path.of("tests", "fixtures"));
		when(this.history.unenrichedSettledSales(2)).thenReturn(List.of());

		new TradeEnrichmentService(this.history, CLOCK, 2).enrich(client);

		verify(this.history).unenrichedSettledSales(2);
	}

	@Test
	@DisplayName("a rate limit ends the batch and propagates; nothing is marked enriched")
	void rateLimitEndsTheBatch() {
		ScClient client = mock(ScClient.class);
		when(client.run(anyString(), anyMap()))
				.thenThrow(new BrokerException.RateLimited("try later"));
		when(this.history.unenrichedSettledSales(5)).thenReturn(List.of("tx-1", "tx-2"));

		assertThatExceptionOfType(BrokerException.RateLimited.class)
				.isThrownBy(() -> new TradeEnrichmentService(this.history, CLOCK, 5)
						.enrich(client));

		verify(this.history, never()).enrich(anyString(), any());
	}

	@Test
	@DisplayName("a detail record with no trade section is never stamped enriched")
	void emptyDetailRecordIsNotStamped() {
		ScClient client = mock(ScClient.class);
		ObjectNode envelope = JsonMapper.builder().build().createObjectNode();
		envelope.putObject("result");
		when(client.run(anyString(), anyMap())).thenReturn(envelope);
		when(this.history.unenrichedSettledSales(5)).thenReturn(List.of("tx-empty"));

		int done = new TradeEnrichmentService(this.history, CLOCK, 5).enrich(client);

		assertThat(done).isZero();
		verify(this.history, never()).enrich(anyString(), any());
	}

	@Test
	@DisplayName("one failed sale is skipped and left retryable; the rest of the batch proceeds")
	void failureLeavesTheSaleRetryable() {
		ScClient live = ScClient.offline(GUARD, Path.of("tests", "fixtures"));
		ScClient client = mock(ScClient.class);
		when(client.run(anyString(), anyMap()))
				.thenThrow(new BrokerException("details unavailable"))
				.thenAnswer(invocation -> live.run("broker transaction details",
						Map.of("transaction_id", "tx-0001")));
		when(this.history.unenrichedSettledSales(5)).thenReturn(List.of("tx-broken", "tx-0001"));

		int done = new TradeEnrichmentService(this.history, CLOCK, 5).enrich(client);

		assertThat(done).as("the failure cost one sale, not the batch").isEqualTo(1);
		verify(this.history, never()).enrich(eq("tx-broken"), any());
		verify(this.history).enrich(eq("tx-0001"), any());
	}

	@Test
	@DisplayName("a failed fetch still counts as a call spent")
	void failuresCountAsCallsSpent() {
		// The figure the sync divides its shared detail budget by. Counting successes instead
		// hands income the slots the failures already paid for, and the tick spends past its
		// ceiling — with two bad sales in a batch of five, five calls become seven.
		ScClient client = mock(ScClient.class);
		when(client.run(anyString(), anyMap()))
				.thenThrow(new BrokerException("details unavailable"));
		when(this.history.unenrichedSettledSales(5)).thenReturn(List.of("tx-a", "tx-b"));

		TradeEnrichmentService.Spent spent =
				new TradeEnrichmentService(this.history, CLOCK, 5).enrichSpending(client);

		assertThat(spent.enriched()).isZero();
		assertThat(spent.calls())
				.as("two attempts, two calls — spent even though nothing was stored")
				.isEqualTo(2);
	}

	@Test
	@DisplayName("an ended session stops the batch and puts no sale on the skip list")
	void endedSessionSkipsNoSale() {
		ScClient live = ScClient.offline(GUARD, Path.of("tests", "fixtures"));
		ScClient client = mock(ScClient.class);
		when(client.run(anyString(), anyMap())).thenThrow(new BrokerException.SessionExpired())
				.thenAnswer(invocation -> live.run("broker transaction details", Map.of("transaction_id", "tx-0001")));
		when(this.history.unenrichedSettledSales(5)).thenReturn(List.of("tx-0001"));
		TradeEnrichmentService service = new TradeEnrichmentService(this.history, CLOCK, 5);

		assertThatExceptionOfType(BrokerException.SessionExpired.class).isThrownBy(() -> service.enrich(client));

		assertThat(service.enrich(client)).as("after the next sign-in the sale is read").isEqualTo(1);
	}

	@Test
	@DisplayName("failed reads count against the batch, so a bad run never costs more than one batch")
	void failuresStayInsideTheBatch() {
		ScClient client = mock(ScClient.class);
		when(client.run(anyString(), anyMap())).thenThrow(new BrokerException("details unavailable"));
		when(this.history.unenrichedSettledSales(2)).thenReturn(List.of("tx-1", "tx-2", "tx-3"));

		assertThat(new TradeEnrichmentService(this.history, CLOCK, 2).enrichSpending(client).calls()).isEqualTo(2);
	}
}
