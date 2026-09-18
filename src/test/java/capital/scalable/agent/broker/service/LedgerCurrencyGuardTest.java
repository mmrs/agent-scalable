package capital.scalable.agent.broker.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.ObservedTrade;
import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.engine.model.Trade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The currency guard on the ledger's input, against the {@code trade-history-enrichment} delta.
 *
 * <p>Income has had this since it was built — {@code PnlReport.sameCurrency()} filters a foreign
 * dividend out of the totals and states the count. Trades never did: a foreign sale was
 * FIFO-matched and summed like any other.
 */
@DisplayName("the ledger never totals across currencies")
class LedgerCurrencyGuardTest {

	private static final Instant NOW = Instant.parse("2026-09-17T12:00:00Z");

	@Test
	@DisplayName("a foreign sale is left out of the ledger and counted, not summed into it")
	void foreignTradesAreNamedNotSummed() {
		TradeNormaliserService normaliser = normaliserHolding(
				trade("tx-eur", "EUR"), trade("tx-usd", "USD"));

		TradeNormaliserService.CachedLedger cached = normaliser.cachedForLedger(offlineClient());

		assertThat(cached.trades()).hasSize(1);
		assertThat(cached.foreignCurrency()).isEqualTo(1);
	}

	@Test
	@DisplayName("a trade whose currency was never observed is kept, not treated as foreign")
	void unobservedCurrencyIsNotInvented() {
		// Every row cached before the field was read carries null. Treating null as foreign would
		// empty the ledger on the first run after an upgrade — the whole history at once.
		TradeNormaliserService normaliser = normaliserHolding(
				trade("tx-old", null), trade("tx-new", "EUR"));

		TradeNormaliserService.CachedLedger cached = normaliser.cachedForLedger(offlineClient());

		assertThat(cached.trades()).hasSize(2);
		assertThat(cached.foreignCurrency()).isZero();
	}

	@Test
	@DisplayName("with no account currency named, nothing is excluded")
	void unconfiguredCurrencyExcludesNothing() {
		TradeNormaliserService normaliser = normaliserIn(null,
				trade("tx-eur", "EUR"), trade("tx-usd", "USD"));

		assertThat(normaliser.cachedForLedger(offlineClient()).trades()).hasSize(2);
	}

	@Test
	@DisplayName("the comparison ignores case, because the feed's spelling is not a fact about money")
	void currencyComparisonIgnoresCase() {
		TradeNormaliserService normaliser = normaliserHolding(trade("tx-lower", "eur"));

		assertThat(normaliser.cachedForLedger(offlineClient()).foreignCurrency()).isZero();
	}

	private static ObservedTrade trade(String txId, String currency) {
		return new ObservedTrade(
				new Trade(LocalDate.parse("2026-09-01"), "US1", "Some Corp", Trade.Kind.BUY,
						BigDecimal.TEN, new BigDecimal("1000")),
				LocalDateTime.parse("2026-09-01T10:00:00"), txId, "settled", false, currency);
	}

	private static TradeNormaliserService normaliserHolding(ObservedTrade... trades) {
		return normaliserIn("EUR", trades);
	}

	private static TradeNormaliserService normaliserIn(String accountCurrency,
			ObservedTrade... trades) {
		TradeHistoryRepository history = mock(TradeHistoryRepository.class);
		when(history.all()).thenReturn(List.of(trades));
		when(history.taxByTransaction()).thenReturn(Map.of());
		when(history.isEmpty()).thenReturn(false);

		TradeNormaliserService normaliser = new TradeNormaliserService();
		normaliser.cacheHistoryWith(history, java.time.Duration.ofDays(30),
				java.time.Duration.ofHours(6), java.time.Duration.ofDays(1),
				Clock.fixed(NOW, ZoneOffset.UTC));
		normaliser.reportInCurrency(accountCurrency);
		return normaliser;
	}

	/** Offline is not used here — the guard runs on the cached path, which never calls out. */
	private static ScClient offlineClient() {
		ScClient client = mock(ScClient.class);
		when(client.isOffline()).thenReturn(false);
		return client;
	}
}
