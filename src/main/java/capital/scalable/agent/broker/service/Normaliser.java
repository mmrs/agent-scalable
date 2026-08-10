package capital.scalable.agent.broker.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;

import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;

/**
 * Turns broker envelopes into what the engine reasons about.
 *
 * <p>Field names are probed across several spellings because the CLI has moved them between
 * versions, and a normaliser that silently produced nulls would let the engine emit confident
 * verdicts about zeros.
 *
 * <p>Two positions never reach the engine, for different reasons:
 *
 * <ul>
 * <li><b>Zero quantity</b> — a fully sold position lingers in the broker's response. Dropped
 * silently; there is nothing to report.
 * <li><b>No quote</b> — reported as an issue and excluded from holdings entirely, rather than
 * evaluated into a verdict full of nulls. Confirmed against the Python baselines, where an
 * unpriced instrument appears in {@code issues} and in neither {@code holdings} nor
 * {@code verdicts}.
 * </ul>
 */
public class Normaliser {

	/** What was read, and what could not be. */
	public record Result(List<Holding> holdings, List<String> issues) {
	}

	private static final List<String> ITEM_CONTAINERS =
			List.of("items", "holdings", "positions", "data", "results");

	private static final String[] ISIN = { "isin", "instrument.isin", "security.isin" };

	private static final String[] NAME = { "name", "description", "instrument.name" };

	private static final String[] TICKER = { "ticker", "symbol", "instrument.ticker" };

	private static final String[] QUANTITY = { "quantity", "shares", "units" };

	private static final String[] PRICE =
		{ "quote_mid_price", "price", "quote.price", "lastPrice", "quote_price" };

	private static final String[] VALUE = { "valuation", "value", "marketValue" };

	private static final String[] AVG_COST =
		{ "fifo_price", "average_price", "avgPrice", "averageCost", "buy_price" };

	private static final String[] CURRENCY = { "quote_currency", "currency", "valuation_currency" };

	private static final String[] STALE = { "quote_is_outdated", "stale", "isStale" };

	/**
	 * Yesterday's close, under every name the broker has been observed to use for it.
	 *
	 * <p>Absent from this account's responses since 31 July, which is why the day-change row reads
	 * as a dash in both systems. Carried anyway: the field is the broker's to restore, and a
	 * normaliser that cannot receive it would make its return a code change rather than a
	 * non-event.
	 */
	private static final String[] PREVIOUS_CLOSE = { "previousClose", "prevClose",
		"quote.previousClose", "closePreviousDay", "previousDayClose", "referencePrice",
		"closing_reference_point.mid_price" };

	private static final String[] DAY_CHANGE_PERCENT =
		{ "dayChangePercent", "changePercent", "day_change_pct" };

	public Result normaliseHoldings(JsonNode raw, String baseCurrency) {
		List<Holding> holdings = new ArrayList<>();
		List<String> issues = new ArrayList<>();

		for (JsonNode record : items(raw)) {
			String isin = text(record, ISIN, "?");
			String name = text(record, NAME, isin);
			BigDecimal quantity = decimal(record, QUANTITY);

			if (quantity == null || quantity.compareTo(BigDecimal.ZERO) == 0) {
				continue;   // a fully sold position lingers; there is nothing to say about it
			}

			BigDecimal price = decimal(record, PRICE);
			if (price == null) {
				// A valuation without a unit price still yields one.
				BigDecimal value = decimal(record, VALUE);
				if (value != null && value.compareTo(BigDecimal.ZERO) != 0) {
					price = value.divide(quantity, Decimals.MATH);
				}
			}
			if (price == null) {
				issues.add("%s (%s): %s units held but the broker reports no price or valuation "
						.formatted(name, isin, quantity.stripTrailingZeros().toPlainString())
						+ "— excluded from all signals.");
				continue;
			}

			holdings.add(new Holding(isin, name, textOrNull(record, TICKER), quantity, price,
					decimal(record, AVG_COST), text(record, CURRENCY, baseCurrency),
					previousClose(record, price), decimal(record, VALUE)));
		}
		return new Result(List.copyOf(holdings), List.copyOf(issues));
	}

	/**
	 * The previous close, taken directly or derived from a day-change percentage.
	 *
	 * <p>Some responses carry the move instead of the level. Deriving the level from it is exact
	 * arithmetic rather than an estimate, and it means the two shapes produce the same figure —
	 * except at -100%, where the division has no answer and none is invented.
	 */
	private static BigDecimal previousClose(JsonNode record, BigDecimal price) {
		BigDecimal direct = decimal(record, PREVIOUS_CLOSE);
		if (direct != null && direct.compareTo(BigDecimal.ZERO) > 0) {
			return direct;
		}
		BigDecimal percent = decimal(record, DAY_CHANGE_PERCENT);
		if (percent == null || price == null
				|| percent.compareTo(new BigDecimal("-100")) <= 0) {
			return null;
		}
		BigDecimal factor = BigDecimal.ONE.add(percent.divide(new BigDecimal("100"), Decimals.MATH));
		return factor.compareTo(BigDecimal.ZERO) == 0 ? null : price.divide(factor, Decimals.MATH);
	}

	/**
	 * The previous close implied by a single quote response, or null when it says nothing.
	 *
	 * <p>The quote carries no close directly; it carries a set of performance figures by
	 * timeframe, of which INTRADAY is today's move as a fraction. The close is recovered from it
	 * and the current price so the rest of the system keeps working in closes — a watch item and a
	 * holding then compute their day change the same way, from the same field.
	 */
	public java.math.BigDecimal previousCloseFromQuote(JsonNode raw, java.math.BigDecimal price) {
		if (raw == null || price == null || price.compareTo(java.math.BigDecimal.ZERO) <= 0) {
			return null;
		}
		JsonNode result = raw.get("result") == null ? raw : raw.get("result");
		JsonNode performances = result.get("quote_performances");
		if (performances == null || !performances.isArray()) {
			return null;
		}
		for (JsonNode entry : performances) {
			JsonNode timeframe = entry.get("timeframe");
			if (timeframe == null || !"INTRADAY".equalsIgnoreCase(timeframe.asString(""))) {
				continue;
			}
			JsonNode performance = entry.get("performance");
			if (performance == null || performance.isNull()) {
				return null;
			}
			java.math.BigDecimal factor = java.math.BigDecimal.ONE
					.add(new java.math.BigDecimal(performance.asString()));
			// A factor of zero would mean the price fell to nothing since the close; it is a bad
			// reading rather than a move, and dividing by it is how that becomes an exception.
			return factor.compareTo(java.math.BigDecimal.ZERO) <= 0 ? null
					: price.divide(factor, Decimals.MATH);
		}
		return null;
	}

	public List<WatchItem> normaliseWatchlist(JsonNode raw, String baseCurrency) {
		List<WatchItem> out = new ArrayList<>();
		for (JsonNode record : items(raw)) {
			String isin = text(record, ISIN, "?");
			BigDecimal price = decimal(record, PRICE);
			if (price == null) {
				// Noise, not an error: a watchlist row the broker cannot price cannot be watched,
				// and downstream a null price is a render crash, not a dash — the brief template
				// formats it unconditionally.
				continue;
			}
			out.add(new WatchItem(isin, text(record, NAME, isin), textOrNull(record, TICKER),
					price, text(record, CURRENCY, baseCurrency), flag(record, STALE),
					previousClose(record, price)));
		}
		return List.copyOf(out);
	}

	private static Iterable<JsonNode> items(JsonNode raw) {
		if (raw == null) {
			return List.of();
		}
		if (raw.isArray()) {
			return raw;
		}
		for (String container : ITEM_CONTAINERS) {
			JsonNode node = raw.get(container);
			if (node != null && node.isArray()) {
				return node;
			}
			if (node != null && node.isObject()) {
				// One level of nesting: {"result": {"items": [...]}}
				for (String inner : ITEM_CONTAINERS) {
					JsonNode nested = node.get(inner);
					if (nested != null && nested.isArray()) {
						return nested;
					}
				}
			}
		}
		JsonNode result = raw.get("result");
		if (result != null) {
			return items(result);
		}
		return List.of();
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

	private static BigDecimal decimal(JsonNode record, String[] paths) {
		JsonNode node = first(record, paths);
		if (node == null || node.isObject() || node.isArray()) {
			return null;
		}
		try {
			return new BigDecimal(node.asText());
		}
		catch (NumberFormatException ex) {
			return null;   // a value that is not a number is absent, never zero
		}
	}

	private static String text(JsonNode record, String[] paths, String fallback) {
		String value = textOrNull(record, paths);
		return value == null ? fallback : value;
	}

	private static String textOrNull(JsonNode record, String[] paths) {
		JsonNode node = first(record, paths);
		return (node == null || node.isObject() || node.isArray()) ? null : node.asText();
	}

	private static boolean flag(JsonNode record, String[] paths) {
		JsonNode node = first(record, paths);
		return node != null && node.isBoolean() && node.asBoolean();
	}
}
