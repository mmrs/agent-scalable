package capital.scalable.agent.broker.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.engine.model.Trade;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The transaction feed's normaliser, which nothing else covered: every filter and the ordering
 * here changes a realized figure when it is wrong.
 */
class TradeNormaliserServiceTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final TradeNormaliserService normaliser = new TradeNormaliserService();

	private static JsonNode json(String body) {
		return MAPPER.readTree(body);
	}

	private static String trade(String id, String when, String side, String isin) {
		return "{\"id\": \"" + id + "\", \"status\": \"settled\", \"side\": \"" + side + "\", "
				+ "\"last_event_datetime\": \"" + when + "\", \"quantity\": 1, "
				+ "\"amount\": 100, \"isin\": \"" + isin + "\"}";
	}

	/** Two pages, newest first, the way the feed orders them. */
	private JsonNode twoPages(Map<String, Object> flags, List<Map<String, Object>> requested) {
		requested.add(flags);
		if (flags.containsKey("cursor")) {
			return json("{\"items\": [" + trade("old", "2026-01-02T10:00:00Z", "buy", "US1") + "]}");
		}
		return json("{\"items\": [" + trade("new", "2026-06-02T10:00:00Z", "sell", "US1")
				+ "], \"nextCursor\": \"page-2\"}");
	}

	private static String swap(String id, String type, String isin, String amount) {
		return "{\"id\": \"" + id + "\", \"status\": \"SETTLED\", "
				+ "\"type\": \"NON_TRADE_SECURITY_TRANSACTION\", "
				+ "\"non_trade_security_transaction_type\": \"" + type + "\", "
				+ "\"last_event_datetime\": \"2026-11-19T00:00:00.000Z\", \"quantity\": 4, "
				+ "\"amount\": " + amount + ", \"isin\": \"" + isin + "\"}";
	}

	@Test
	@DisplayName("an IPO allocation is a buy of the share it was swapped into; other swaps are not trades")
	void anIpoAllocationIsABuy() {
		String records = "{\"items\": [" + String.join(", ",
				swap("IPO_1", "SWAP_IN", "XI1", "303"),
				swap("77_p_1", "SWAP_OUT", "XI1", "0"),
				swap("77_p", "SWAP_IN", "US1", "0"),
				swap("88_p", "SWAP_IN", "US2", "1.45")) + "]}";

		List<Trade> trades = this.normaliser.fetchPages(flags -> json(records), false);

		assertThat(trades).singleElement().satisfies(trade -> {
			assertThat(trade.isin()).isEqualTo("US1");
			assertThat(trade.kind()).isEqualTo(Trade.Kind.BUY);
			assertThat(trade.quantity()).isEqualByComparingTo("4");
			assertThat(trade.amount()).isEqualByComparingTo("-303");
		});
	}

	@Test
	@DisplayName("every page of a filtered fetch is still followed to the end")
	void aFilteredFetchStillPagesToExhaustion() {
		// The lesson from losing 8 of 700 sales: narrowing the request is safe, stopping early is
		// not. The broker decides what falls in the window; the cursor decides when it is finished.
		List<Map<String, Object>> requested = new ArrayList<>();

		List<Trade> trades = this.normaliser.fetchPages(flags -> {
			flags.put("from_time", "2026-06-01T00:00:00Z");
			return twoPages(flags, requested);
		}, false);

		assertThat(requested).hasSize(2);
		assertThat(trades).hasSize(2);
		assertThat(requested).allSatisfy(flags ->
				assertThat(flags).containsEntry("from_time", "2026-06-01T00:00:00Z"));
	}

	@Test
	@DisplayName("an unfiltered fetch sends no window at all")
	void anUnfilteredFetchSendsNoWindow() {
		// The half that proves the assertion above can fail: a cold cache must ask for everything,
		// and a stray window here would silently truncate the history the ledger pairs against.
		List<Map<String, Object>> requested = new ArrayList<>();

		this.normaliser.fetchPages(flags -> twoPages(flags, requested), false);

		assertThat(requested).hasSize(2);
		assertThat(requested).allSatisfy(flags -> assertThat(flags).doesNotContainKey("from_time"));
	}

	@Test
	@DisplayName("same-day trades order by clock time, not by feed order")
	void sameDayTradesOrderByClock() {
		// The broker returned the sell first. Date-only sorting kept that order, so FIFO paired
		// the sale against nothing — a phantom unmatched sale whose buy sat unspent.
		List<Trade> trades = this.normaliser.normalise(json("{\"items\": ["
				+ trade("t2", "2026-03-05T15:00:00Z", "sell", "US1") + ","
				+ trade("t1", "2026-03-05T09:00:00Z", "buy", "US1") + "]}"));

		assertThat(trades).extracting(Trade::kind)
				.containsExactly(Trade.Kind.BUY, Trade.Kind.SELL);
	}

	@Test
	@DisplayName("same-day, same-time trades fall back to the transaction id")
	void sameTimeFallsBackToTheId() {
		List<Trade> trades = this.normaliser.normalise(json("{\"items\": ["
				+ trade("b", "2026-03-05T09:00:00Z", "sell", "US1") + ","
				+ trade("a", "2026-03-05T09:00:00Z", "buy", "US1") + "]}"));

		assertThat(trades).extracting(Trade::kind)
				.containsExactly(Trade.Kind.BUY, Trade.Kind.SELL);
	}

	@Test
	@DisplayName("the cursor is followed until the broker stops returning one")
	void cursorIsFollowed() {
		List<Map<String, Object>> requested = new ArrayList<>();

		List<Trade> trades = this.normaliser.fetchPages(flags -> {
			requested.add(flags);
			if (flags.containsKey("cursor")) {
				return json("{\"items\": [" + trade("t1", "2026-01-02T10:00:00Z", "buy", "US1")
						+ "]}");
			}
			return json("{\"items\": [" + trade("t2", "2026-06-02T10:00:00Z", "sell", "US1")
					+ "], \"nextCursor\": \"page-2\"}");
		}, false);

		assertThat(requested).hasSize(2);
		assertThat(requested.get(0)).containsEntry("page_size", 100).doesNotContainKey("cursor");
		assertThat(requested.get(1)).containsEntry("cursor", "page-2");
		// The old buy from the second page must land before the sale from the first: one page was
		// never the history, and the ledger pairs sales against the OLDEST open buys.
		assertThat(trades).extracting(Trade::kind)
				.containsExactly(Trade.Kind.BUY, Trade.Kind.SELL);
	}

	@Test
	@DisplayName("an offline read stops after the first page, cursor or not")
	void offlineStopsAfterOnePage() {
		List<Map<String, Object>> requested = new ArrayList<>();

		this.normaliser.fetchPages(flags -> {
			requested.add(flags);
			return json("{\"items\": [" + trade("t1", "2026-01-02T10:00:00Z", "buy", "US1")
					+ "], \"nextCursor\": \"page-2\"}");
		}, true);

		assertThat(requested).hasSize(1);
	}

	@Test
	@DisplayName("a cursor that stops advancing ends the loop with no duplicates")
	void stuckCursorEndsTheLoop() {
		// A common terminal-page shape: the API echoes the same cursor on the last non-empty
		// page. Following it re-fetches that page forever, and every lap re-adds the same
		// trades — the ledger would total hundreds of copies of the history with no error.
		List<Map<String, Object>> requested = new ArrayList<>();

		List<Trade> trades = this.normaliser.fetchPages(flags -> {
			requested.add(flags);
			return json("{\"items\": [" + trade("t1", "2026-01-02T10:00:00Z", "buy", "US1")
					+ "], \"nextCursor\": \"stuck\"}");
		}, false);

		assertThat(requested).hasSize(2);
		assertThat(trades).as("the echoed page must be counted once, not once per lap").hasSize(1);
	}

	@Test
	@DisplayName("a non-string next field is not mistaken for a cursor")
	void nonStringNextIsNotACursor() {
		List<Map<String, Object>> requested = new ArrayList<>();

		this.normaliser.fetchPages(flags -> {
			requested.add(flags);
			return json("{\"items\": [" + trade("t1", "2026-01-02T10:00:00Z", "buy", "US1")
					+ "], \"next\": true}");
		}, false);

		assertThat(requested).hasSize(1);
	}

	@Test
	@DisplayName("a cross-midnight timestamp pairs by its own local day, matching the trade date")
	void crossDayTimestampOrdersByLocalClock() {
		// Sorting by instant while dating by local clock inverted this pair: the buy at
		// 23:00-05:00 is 04:00Z the NEXT day, so it sorted after a date-only sell dated
		// tomorrow — a phantom unmatched sale whose buy sat unspent.
		List<Trade> trades = this.normaliser.normalise(json("{\"items\": ["
				+ "{\"id\": \"s\", \"status\": \"settled\", \"side\": \"sell\", "
				+ "\"date\": \"2026-03-06\", \"quantity\": 1, \"amount\": 100, \"isin\": \"US1\"},"
				+ trade("b", "2026-03-05T23:00:00-05:00", "buy", "US1") + "]}"));

		assertThat(trades).extracting(Trade::kind)
				.containsExactly(Trade.Kind.BUY, Trade.Kind.SELL);
	}

	@Test
	@DisplayName("an empty page ends the loop even when a cursor is still offered")
	void emptyPageEndsTheLoop() {
		List<Map<String, Object>> requested = new ArrayList<>();

		// An empty page with a FRESH cursor is followed — a filtered read can return one
		// mid-stream, and stopping there silently truncated everything older. The walk ends
		// on the unchanged cursor, exactly as a non-empty terminal page does.
		this.normaliser.fetchPages(flags -> {
			requested.add(flags);
			return json("{\"items\": [], \"nextCursor\": \"forever\"}");
		}, false);

		assertThat(requested).hasSize(2);
		assertThat(requested.get(1)).containsEntry("cursor", "forever");
	}

	@Test
	@DisplayName("pending, rejected, cancelled and non-trade rows never reach the ledger")
	void filtersHold() {
		// REJECTED appears in the real feed and never in the fixture. It passes because the
		// status filter is an allow-list — pinned here so it cannot become a deny-list that
		// admits every spelling nobody thought of.
		List<Trade> trades = this.normaliser.normalise(json("{\"items\": ["
				+ "{\"id\": \"p\", \"status\": \"pending\", \"side\": \"buy\", "
				+ "\"last_event_datetime\": \"2026-03-05T09:00:00Z\", \"quantity\": 1, "
				+ "\"amount\": 100, \"isin\": \"US1\"},"
				+ "{\"id\": \"r\", \"status\": \"rejected\", \"side\": \"buy\", "
				+ "\"last_event_datetime\": \"2026-03-05T09:00:00Z\", \"quantity\": 1, "
				+ "\"amount\": 100, \"isin\": \"US1\"},"
				+ "{\"id\": \"c\", \"status\": \"settled\", \"side\": \"buy\", "
				+ "\"is_cancellation\": true, "
				+ "\"last_event_datetime\": \"2026-03-05T09:00:00Z\", \"quantity\": 1, "
				+ "\"amount\": 100, \"isin\": \"US1\"},"
				+ "{\"id\": \"d\", \"status\": \"settled\", \"side\": \"dividend\", "
				+ "\"last_event_datetime\": \"2026-03-05T09:00:00Z\", \"quantity\": 1, "
				+ "\"amount\": 100, \"isin\": \"US1\"},"
				+ trade("ok", "2026-03-05T09:00:00Z", "buy", "US1") + "]}"));

		assertThat(trades).hasSize(1);
		assertThat(trades.get(0).kind()).isEqualTo(Trade.Kind.BUY);
	}

	@Test
	@DisplayName("a date-only spelling still normalises, ordered at midnight")
	void dateOnlySpellingNormalises() {
		List<Trade> trades = this.normaliser.normalise(json("{\"items\": ["
				+ "{\"id\": \"t1\", \"status\": \"settled\", \"side\": \"buy\", "
				+ "\"date\": \"2026-03-05\", \"quantity\": 1, "
				+ "\"amount\": 100, \"isin\": \"US1\"}]}"));

		assertThat(trades).hasSize(1);
		assertThat(trades.get(0).when()).isEqualTo("2026-03-05");
	}
}
