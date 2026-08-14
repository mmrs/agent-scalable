package capital.scalable.agent.broker.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.broker.model.ObservedTrade;
import capital.scalable.agent.engine.model.Trade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The trade cache against a real database, where identity and order are decided.
 *
 * <p>The in-memory double cannot cover either: it holds objects in a map, so a shared document id
 * and an unstable sort are faults only the store can have. It had both — 25 sales vanished from a
 * 700-sale ledger, and 9 more reported unmatched.
 */
@DisplayName("the trade history cache in MongoDB")
class MongoTradeHistoryRepositoryTest {

	private static final String DATABASE = "agent_trade_history_test";

	private static final Instant WRITTEN = Instant.parse("2026-08-13T20:00:00Z");

	private static final String DAY = "2026-08-11";

	private static final LocalDateTime CUTOFF = LocalDateTime.parse("2026-08-12T00:00:00");

	private static MongoTestSupport.Handle mongo;

	private static MongoTradeHistoryRepository history;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		if (mongo != null) {
			history = new MongoTradeHistoryRepository(
					mongo.repository(TradeHistoryDocumentRepository.class));
		}
	}

	@AfterAll
	static void cleanUp() {
		if (mongo != null) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		assumeTrue(mongo != null, "no Docker — skipping");
		mongo.dropDatabase();
	}

	private static ObservedTrade observed(String txId, String day, String time, String isin,
			String amount) {
		return new ObservedTrade(
				new Trade(LocalDate.parse(day), isin, isin, Trade.Kind.BUY, BigDecimal.ONE,
						new BigDecimal(amount)),
				LocalDateTime.parse(day + "T" + time), txId, "settled", false);
	}

	@Test
	@DisplayName("two trades alike in every field but the broker's id are both kept")
	void alikeTransactionsAreBothKept() {
		// One order filled in two parts, or a position bought in equal tranches. Only the broker's
		// id tells them apart; anything derived from the rest loses a purchase, and the sale it
		// should have paired with then reports unmatched.
		history.cache(List.of(
				observed("tx-1", DAY, "10:00:00", "US1", "1000"),
				observed("tx-2", DAY, "10:00:00", "US1", "1000")), WRITTEN);

		assertThat(history.cachedBefore(CUTOFF)).hasSize(2);
	}

	@Test
	@DisplayName("re-writing the same transaction replaces it rather than adding a second")
	void reWritingATransactionReplacesIt() {
		// The other half: the window is re-fetched on every build, so without id-keyed writes each
		// one would add another copy and inflate the realized total.
		List<ObservedTrade> same = List.of(observed("tx-1", DAY, "10:00:00", "US1", "1000"));

		history.cache(same, WRITTEN);
		history.cache(same, WRITTEN);

		assertThat(history.cachedBefore(CUTOFF)).hasSize(1);
		assertThat(mongo.template().getCollection("trade_history").countDocuments()).isEqualTo(1);
	}

	@Test
	@DisplayName("order comes back by the broker's own clock, not by insertion")
	void orderFollowsTheTimestamp() {
		// FIFO pairs a sale against the oldest open buy, so a same-day pair restored the wrong way
		// round reports the sale unmatched. Written newest-first to prove the sort is doing it.
		history.cache(List.of(
				observed("tx-late", DAY, "15:30:00", "CCC", "300"),
				observed("tx-early", DAY, "09:05:00", "AAA", "100"),
				observed("tx-mid", DAY, "11:45:00", "BBB", "200")), WRITTEN);

		assertThat(history.cachedBefore(CUTOFF))
				.extracting(row -> row.trade().isin())
				.containsExactly("AAA", "BBB", "CCC");
	}

	@Test
	@DisplayName("the cut is exclusive, so the live window is never served from the cache")
	void theCutIsExclusive() {
		// A trade exactly at midnight belongs to the broker's side. Serving it from here too is how
		// one trade would be counted twice.
		history.cache(List.of(
				observed("tx-before", DAY, "23:59:59", "AAA", "100"),
				observed("tx-at", "2026-08-12", "00:00:00", "BBB", "200")), WRITTEN);

		assertThat(history.cachedBefore(CUTOFF))
				.extracting(row -> row.trade().isin()).containsExactly("AAA");
	}

	@Test
	@DisplayName("the broker's status, cancellation and timestamp survive")
	void brokerFieldsRoundTrip() {
		// Stored so a cached row says why it was kept, rather than only that it was.
		history.cache(List.of(observed("tx-1", DAY, "10:00:00", "US1", "1000")), WRITTEN);

		assertThat(history.cachedBefore(CUTOFF)).singleElement().satisfies(row -> {
			assertThat(row.status()).isEqualTo("settled");
			assertThat(row.cancelled()).isFalse();
			assertThat(row.txId()).isEqualTo("tx-1");
			assertThat(row.at()).isEqualTo(LocalDateTime.parse(DAY + "T10:00:00"));
			assertThat(row.trade().when()).as("the date is the timestamp's, never a second copy")
					.isEqualTo(LocalDate.parse(DAY));
		});
	}

	@Test
	@DisplayName("amounts survive the Decimal128 round trip unrounded")
	void decimalsRoundTrip() {
		history.cache(List.of(observed("tx-1", DAY, "10:00:00", "US1", "1452.025")), WRITTEN);

		assertThat(history.cachedBefore(CUTOFF)).singleElement()
				.extracting(row -> row.trade().amount())
				.isEqualTo(new BigDecimal("1452.025"));
	}

	@Test
	@DisplayName("an empty collection reports empty, which forces a full page-through")
	void emptyIsReported() {
		assertThat(history.isEmpty()).isTrue();

		history.cache(List.of(observed("tx-1", DAY, "10:00:00", "US1", "100")), WRITTEN);

		assertThat(history.isEmpty()).isFalse();
	}
}
