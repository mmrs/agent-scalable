package capital.scalable.agent.broker.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.ObservedTrade;
import capital.scalable.agent.engine.model.Trade;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The cache's contract, which the ledger's totals depend on.
 *
 * <p>A trade stored twice is not a slow report but a wrong one: the realized total is a sum, so a
 * duplicated sale inflates it and nothing about the figure says it happened.
 */
class TradeHistoryCacheTest {

	private static final Instant WRITTEN = Instant.parse("2026-08-13T20:00:00Z");

	private static final LocalDateTime CUTOFF = LocalDateTime.parse("2026-08-12T00:00:00");

	private final TradeHistoryRepository history = new InMemoryTradeHistoryRepository();

	private static ObservedTrade observed(String txId, String day, String time, String isin) {
		return new ObservedTrade(
				new Trade(LocalDate.parse(day), isin, isin, Trade.Kind.BUY, BigDecimal.ONE,
						new BigDecimal("100")),
				LocalDateTime.parse(day + "T" + time), txId, "settled", false);
	}

	@Test
	@DisplayName("the same transaction written twice is one row")
	void writingATransactionTwiceKeepsOneRow() {
		// Keyed by the broker's id, so a re-fetch overwrites rather than adds. Without that the
		// realized total would climb on every build with nothing to show it had.
		List<ObservedTrade> one = List.of(observed("tx-1", "2026-08-11", "10:00:00", "US1"));

		this.history.cache(one, WRITTEN);
		this.history.cache(one, WRITTEN);

		assertThat(this.history.cachedBefore(CUTOFF)).hasSize(1);
	}

	@Test
	@DisplayName("different transactions alike in every other field are both kept")
	void alikeTransactionsAreBothKept() {
		// The half that proves the row above is de-duplicated by id and not by content: one order
		// filled in two parts is two trades, and losing one leaves a sale unmatched.
		this.history.cache(List.of(
				observed("tx-1", "2026-08-11", "10:00:00", "US1"),
				observed("tx-2", "2026-08-11", "10:00:00", "US1")), WRITTEN);

		assertThat(this.history.cachedBefore(CUTOFF)).hasSize(2);
	}

	@Test
	@DisplayName("rows come back in the broker's clock order")
	void orderFollowsTheTimestamp() {
		// The in-memory double must answer the contract the store does, or a machine without a
		// database gets a differently ordered ledger from one with it.
		this.history.cache(List.of(
				observed("tx-late", "2026-08-11", "15:30:00", "CCC"),
				observed("tx-early", "2026-08-11", "09:05:00", "AAA")), WRITTEN);

		assertThat(this.history.cachedBefore(CUTOFF))
				.extracting(row -> row.trade().isin()).containsExactly("AAA", "CCC");
	}

	@Test
	@DisplayName("reads stop at the cut, so the live window is never served from here")
	void readsStopAtTheCut() {
		// Trades inside the window come from the broker on every run, so returning them from here
		// too is how the same trade would be counted twice.
		this.history.cache(List.of(
				observed("tx-1", "2026-08-10", "10:00:00", "US1"),
				observed("tx-2", "2026-08-13", "10:00:00", "US2")), WRITTEN);

		assertThat(this.history.cachedBefore(CUTOFF))
				.extracting(row -> row.trade().isin()).containsExactly("US1");
	}

	@Test
	@DisplayName("an empty cache says so, which is what forces a full page-through")
	void emptyCacheIsReported() {
		assertThat(this.history.isEmpty()).isTrue();
		assertThat(this.history.oldestWrite()).isEmpty();
		assertThat(this.history.cachedBefore(CUTOFF)).isEmpty();
	}

	@Test
	@DisplayName("the oldest write is what the age-out is judged by")
	void oldestWriteIsTheEarliestRow() {
		this.history.cache(List.of(observed("tx-1", "2026-08-10", "10:00:00", "US1")), WRITTEN);
		this.history.cache(List.of(observed("tx-2", "2026-08-11", "10:00:00", "US2")),
				WRITTEN.plusSeconds(3600));

		assertThat(this.history.isEmpty()).isFalse();
		assertThat(this.history.oldestWrite()).contains(WRITTEN);
	}
}
