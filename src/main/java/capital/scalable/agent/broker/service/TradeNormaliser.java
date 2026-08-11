package capital.scalable.agent.broker.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.engine.model.Trade;

/**
 * Turns the broker's transaction history into the trades the FIFO ledger consumes.
 *
 * <p>Three filters, each of which changes a realized figure if it is wrong:
 *
 * <ul>
 * <li><b>Only settled trades.</b> A pending sale has not happened; counting it would report a gain
 * that may never exist. This is the filter that silently defeated a parity scenario earlier, when
 * a synthetic trade inherited {@code PENDING} and vanished.
 * <li><b>No cancellations.</b> A cancelled order is not a trade.
 * <li><b>Buys and sells only.</b> Dividends, fees and transfers move cash without creating or
 * closing a position, so including them would attribute a gain to the wrong event.
 * </ul>
 *
 * <p>Ordering is chronological and stable. FIFO is meaningless on unordered input, and two trades
 * on the same day must resolve the same way on every run.
 */
public class TradeNormaliser {

	private static final List<String> COMPLETED =
			List.of("settled", "executed", "filled", "completed", "done");

	private static final String[] ISIN = { "isin", "instrument.isin", "security.isin" };

	private static final String[] NAME = { "description", "name", "instrument.name" };

	private static final String[] QUANTITY = { "quantity", "shares", "units" };

	private static final String[] AMOUNT = { "amount", "total", "totalAmount", "netAmount" };

	private static final String[] WHEN =
		{ "last_event_datetime", "date", "executedAt", "timestamp", "tradeDate", "settlementDate" };

	private static final String[] SIDE = { "side", "direction", "type" };

	private static final String[] STATUS = { "status", "state" };

	private static final String[] TX_ID = { "id", "transactionId", "reference", "uuid" };

	// `result.cursor` is where this broker actually puts it, and it is listed first because every
	// other spelling here is speculative. Its absence was not a missing page — it ended paging
	// after the first, silently: `items` has its own `result` fallback, so trades still arrived and
	// only the *oldest* ones went missing. The visible symptom was sales reporting as unmatched
	// with their purchase blamed on the broker's history depth, four years of which was being read
	// and discarded.
	private static final String[] CURSOR = { "result.cursor", "cursor", "nextCursor",
		"paging.nextCursor", "pageInfo.endCursor", "next" };

	private static final int PAGE_SIZE = 100;

	/** A hard stop, not a tunable: no real history reaches it, a cursor loop would. */
	private static final int MAX_PAGES = 500;

	public List<Trade> normalise(JsonNode raw) {
		List<Extracted> trades = extract(raw);
		return sorted(trades);
	}

	/**
	 * The full history, followed cursor by cursor.
	 *
	 * <p>One page is not the history: the FIFO ledger pairs each sale against the <em>oldest</em>
	 * still-open buys, and the oldest buys are exactly what a single page cuts off — the sale then
	 * reports as unmatched, or worse, matches a newer lot and names the wrong purchase. Offline
	 * reads stop after the first page, since a fixture directory records one envelope per command.
	 */
	public List<Trade> fetch(ScClient client) {
		return fetchPages(flags -> client.run("broker transactions", flags), client.isOffline());
	}

	List<Trade> fetchPages(Function<Map<String, Object>, JsonNode> source,
			boolean offline) {
		List<Extracted> all = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		String cursor = null;
		for (int page = 0; page < MAX_PAGES; page++) {
			Map<String, Object> flags = new LinkedHashMap<>();
			flags.put("page_size", PAGE_SIZE);
			if (cursor != null) {
				flags.put("cursor", cursor);
			}
			JsonNode raw = source.apply(flags);

			boolean empty = !items(raw).iterator().hasNext();
			for (Extracted extracted : extract(raw)) {
				// Deduplicated by transaction id: a server that echoes a page — same cursor, or
				// overlapping pages — must not multiply the ledger's totals. "?" means the feed
				// carried no id at all; those cannot be told apart and are all kept.
				if ("?".equals(extracted.txId()) || seen.add(extracted.txId())) {
					all.add(extracted);
				}
			}

			String next = cursorOf(raw);
			// An unchanged cursor is a terminal page wearing a next-page sign. Following it
			// re-fetches the same page forever.
			if (next == null || next.equals(cursor) || empty || offline) {
				break;
			}
			cursor = next;
		}
		return sorted(all);
	}

	/** A trade plus the two fields that only matter for ordering it. */
	private record Extracted(Trade trade, LocalDateTime at, String txId) {
	}

	private static List<Extracted> extract(JsonNode raw) {
		List<Extracted> trades = new ArrayList<>();

		for (JsonNode record : items(raw)) {
			if (isTrue(record, "is_cancellation", "isCancellation")) {
				continue;
			}
			if (!COMPLETED.contains(lower(text(record, STATUS)))) {
				continue;   // a pending sale has not happened
			}
			Trade.Kind kind = kindOf(lower(text(record, SIDE)));
			if (kind == null) {
				continue;   // dividends, fees, transfers — no position opened or closed
			}
			String rawWhen = text(record, WHEN);
			LocalDate when = dateOf(rawWhen);
			BigDecimal quantity = decimal(record, QUANTITY);
			BigDecimal amount = decimal(record, AMOUNT);
			String isin = text(record, ISIN);

			if (when == null || quantity == null || amount == null || isin == null
					|| quantity.compareTo(BigDecimal.ZERO) == 0) {
				continue;
			}

			trades.add(new Extracted(
					new Trade(when, isin, textOr(record, NAME, isin), kind,
							quantity.abs(), amount),
					timestampOf(rawWhen, when), textOr(record, TX_ID, "?")));
		}
		return trades;
	}

	/**
	 * Chronological by full timestamp, then transaction id. FIFO needs clock order for same-day
	 * trades: a same-day buy-then-sell pair returned sell-first would otherwise pair the sale
	 * against nothing — a phantom unmatched sale whose buy sits unspent. Date-only sorting left
	 * that to whatever order the broker returned the page in.
	 */
	private static List<Trade> sorted(List<Extracted> trades) {
		return trades.stream()
				.sorted(Comparator.comparing(Extracted::at).thenComparing(Extracted::txId))
				.map(Extracted::trade)
				.toList();
	}

	private static LocalDateTime timestampOf(String value, LocalDate when) {
		// Local, not instant: `when` is the record's own local date, and sorting by instant
		// while pairing by local date can invert a cross-day pair (a buy at 23:00-05:00 sorts
		// after a date-only sell dated the next day). One clock for both keeps FIFO coherent.
		if (value != null && !value.isBlank()) {
			try {
				return OffsetDateTime.parse(value).toLocalDateTime();
			}
			catch (DateTimeParseException ex) {
				// Fall through to the zone-less spelling.
			}
			try {
				return LocalDateTime.parse(value);
			}
			catch (DateTimeParseException ex) {
				// Date-only spellings fall through to midnight below.
			}
		}
		return when.atStartOfDay();
	}

	private static String cursorOf(JsonNode raw) {
		// Strings only: a `next: true` flag or a numeric page count is not a cursor, and passing
		// its rendering back as `--cursor true` would at best fail the call and at worst loop.
		JsonNode node = raw == null ? null : first(raw, CURSOR);
		if (node == null || !node.isString()) {
			return null;
		}
		String cursor = node.asString();
		return cursor.isBlank() ? null : cursor;
	}

	private static Trade.Kind kindOf(String side) {
		if (side.contains("buy")) {
			return Trade.Kind.BUY;
		}
		if (side.contains("sell")) {
			return Trade.Kind.SELL;
		}
		return null;
	}

	private static LocalDate dateOf(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return OffsetDateTime.parse(value).toLocalDate();
		}
		catch (DateTimeParseException ex) {
			try {
				return LocalDate.parse(value.substring(0, Math.min(10, value.length())));
			}
			catch (RuntimeException nested) {
				return null;   // an unreadable date is absent, never today
			}
		}
	}

	private static Iterable<JsonNode> items(JsonNode raw) {
		if (raw == null) {
			return List.of();
		}
		if (raw.isArray()) {
			return raw;
		}
		for (String container : List.of("items", "transactions", "results", "data")) {
			JsonNode node = raw.get(container);
			if (node != null && node.isArray()) {
				return node;
			}
		}
		JsonNode result = raw.get("result");
		return result == null ? List.of() : items(result);
	}

	private static JsonNode at(JsonNode record, String path) {
		JsonNode node = record;
		for (String segment : path.split("\\.")) {
			if (node == null) {
				return null;
			}
			node = node.get(segment);
		}
		return (node == null || node.isNull()) ? null : node;
	}

	private static JsonNode first(JsonNode record, String[] paths) {
		for (String path : paths) {
			JsonNode node = at(record, path);
			if (node != null) {
				return node;
			}
		}
		return null;
	}

	private static String text(JsonNode record, String[] paths) {
		JsonNode node = first(record, paths);
		return (node == null || node.isObject() || node.isArray()) ? null : node.asText();
	}

	private static String textOr(JsonNode record, String[] paths, String fallback) {
		String value = text(record, paths);
		return value == null ? fallback : value;
	}

	private static BigDecimal decimal(JsonNode record, String[] paths) {
		JsonNode node = first(record, paths);
		if (node == null || node.isObject() || node.isArray()) {
			return null;
		}
		try {
			return new BigDecimal(node.asText());
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	private static boolean isTrue(JsonNode record, String... paths) {
		JsonNode node = first(record, paths);
		return node != null && node.isBoolean() && node.asBoolean();
	}

	private static String lower(String value) {
		return value == null ? "" : value.toLowerCase(Locale.ROOT);
	}
}
