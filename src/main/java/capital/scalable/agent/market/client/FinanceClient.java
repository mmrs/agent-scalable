package capital.scalable.agent.market.client;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.market.exception.MarketDataException;
import capital.scalable.agent.market.model.ReportTime;

import org.springframework.util.StringUtils;

/**
 * The only place this application calls a public finance API.
 *
 * <p>Reads only: a quote, a span of the earnings calendar, a symbol's past quarters and a symbol
 * search. The day's percentage move is computed here from price and previous close rather than
 * taken from the API's own field, so the figure the user sees is arithmetic this system can explain.
 *
 * <p>The earnings span is one request however long it is, which is what makes a stored forward
 * calendar affordable: a caller pays per symbol, never per day.
 *
 * <p>Absence of a key is a first-class state, not an error to be surprised by: without one the
 * client reports itself unavailable and every caller that does not need market data carries on.
 */
public class FinanceClient {

	private static final String BASE = "https://finnhub.io/api/v1";

	/** Where requests go. Overridable so a test can exercise the request path without calling
	 * finnhub — the suite reached the real host to produce the failures it asserted on. */
	private final String base;

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final HttpClient http;

	private final String apiKey;

	private final Duration timeout;

	private final Duration minInterval;

	private final Object paceLock = new Object();

	private long lastRequestNanos;

	private Consumer<String> usage = name -> { };

	public FinanceClient(String apiKey, Duration timeout) {
		this(apiKey, timeout, Duration.ZERO, BASE);
	}

	public FinanceClient(String apiKey, Duration timeout, Duration minInterval) {
		this(apiKey, timeout, minInterval, BASE);
	}

	FinanceClient(String apiKey, Duration timeout, String base) {
		this(apiKey, timeout, Duration.ZERO, base);
	}

	FinanceClient(String apiKey, Duration timeout, Duration minInterval, String base) {
		this.base = base;
		this.apiKey = apiKey;
		this.timeout = timeout;
		this.minInterval = minInterval;
		this.lastRequestNanos = System.nanoTime() - minInterval.toNanos();
		this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
	}

	/**
	 * Keeps consecutive requests at least the configured interval apart.
	 *
	 * <p>A digest pass covers every configured symbol, most needing two calls — well past the free-tier
	 * per-minute cap when fired back to back. The provider answers the overflow with 429s, each reading as
	 * "no data", so companies actually reporting that day vanish. Pacing buys a slower but complete pass.
	 */
	private void pace() {
		if (this.minInterval.isZero()) {
			return;
		}
		synchronized (this.paceLock) {
			long remaining = this.minInterval.toNanos()
					- (System.nanoTime() - this.lastRequestNanos);
			if (remaining > 0) {
				try {
					Thread.sleep(remaining / 1_000_000, (int) (remaining % 1_000_000));
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					throw new MarketDataException("interrupted while pacing requests", ex);
				}
			}
			this.lastRequestNanos = System.nanoTime();
		}
	}

	/** Attach a tally. Optional. */
	public void recordUsageWith(Consumer<String> usage) {
		this.usage = usage;
	}

	/** Whether market data can be fetched at all. */
	public boolean isAvailable() {
		return StringUtils.hasText(this.apiKey);
	}

	/**
	 * @param previousClose the prior session's close, so the day's move is our own arithmetic
	 */
	public record Quote(String symbol, BigDecimal price, BigDecimal previousClose) {

		/** The day's move, or empty when either side of the subtraction is unknown. */
		public Optional<BigDecimal> changePercent() {
			if (Objects.isNull(this.price) || Objects.isNull(this.previousClose)
					|| this.previousClose.compareTo(BigDecimal.ZERO) == 0) {
				return Optional.empty();
			}
			return Optional.of(this.price.subtract(this.previousClose)
					.divide(this.previousClose, Decimals.MATH)
					.multiply(new BigDecimal("100")));
		}
	}

	/**
	 * One instrument's earnings-calendar entry for a date.
	 *
	 * @param reported whether results are actually out — taken from the presence of an actual EPS
	 *     figure, never from the calendar date. A date says a report is <em>scheduled</em>; only
	 *     an actual figure says it happened.
	 * @param time the provider's {@code hour}, {@link ReportTime#UNKNOWN} when it gives none
	 */
	public record Earnings(String symbol, LocalDate date, boolean reported,
			BigDecimal epsEstimate, BigDecimal epsActual, ReportTime time) {

		public Earnings(String symbol, LocalDate date, boolean reported, BigDecimal epsEstimate,
				BigDecimal epsActual) {
			this(symbol, date, reported, epsEstimate, epsActual, ReportTime.UNKNOWN);
		}
	}

	/**
	 * Every entry the provider holds for one instrument between two dates, inclusive.
	 *
	 * <p>One request covers the whole span. The endpoint always took a range and this client always
	 * passed the same date twice, which is why a horizon cost a request per day per symbol.
	 *
	 * <p>Asking properly makes the span free, leaving the symbol count as the only thing paid for.
	 *
	 * <p>Each entry is dated by its own {@code date} field rather than by the range asked for —
	 * with a span that is the only correct source, and a row whose date is missing or unreadable
	 * is skipped rather than attributed to a date it did not claim.
	 *
	 * <p>Empty when the instrument has no entry in the span — absence is not a failure. Sparse
	 * forward coverage is normal: the provider knows dates weeks out for some names and not
	 * others.
	 */
	public List<Earnings> earnings(String symbol, LocalDate from, LocalDate to) {
		JsonNode body = get("/calendar/earnings?from=" + from + "&to=" + to
				+ "&symbol=" + encode(symbol), "earnings");
		JsonNode rows = Objects.isNull(body) ? null : body.get("earningsCalendar");
		if (Objects.isNull(rows) || !rows.isArray()) {
			return List.of();
		}
		List<Earnings> entries = new ArrayList<>();
		for (JsonNode row : rows) {
			LocalDate date = date(row);
			if (Objects.isNull(date)) {
				continue;
			}
			BigDecimal actual = decimalAllowingZero(row, "epsActual");
			JsonNode hour = row.get("hour");
			entries.add(new Earnings(symbol, date, Objects.nonNull(actual),
					decimalAllowingZero(row, "epsEstimate"), actual,
					ReportTime.fromProvider(Objects.nonNull(hour) && hour.isString()
							? hour.asString() : null)));
		}
		return List.copyOf(entries);
	}

	/**
	 * The single-day form, in terms of the span above so there is one request path.
	 *
	 * <p>Empty when the instrument has no entry for that date — absence is not a failure.
	 */
	public Optional<Earnings> earnings(String symbol, LocalDate date) {
		return earnings(symbol, date, date).stream().findFirst();
	}

	/** One reported quarter, by the quarter's end date rather than its reporting date. */
	public record Quarter(LocalDate period, BigDecimal estimate, BigDecimal actual) {
	}

	/**
	 * The quarters the provider holds actuals for, one request per symbol, newest first as given.
	 *
	 * <p>What a calendar actual is checked against: a figure several times every earlier quarter is
	 * more likely on another scale than a result. A row with no readable period is skipped.
	 */
	public List<Quarter> quarters(String symbol) {
		JsonNode rows = get("/stock/earnings?symbol=" + encode(symbol), "earnings-history");
		if (Objects.isNull(rows) || !rows.isArray()) {
			return List.of();
		}
		List<Quarter> quarters = new ArrayList<>();
		for (JsonNode row : rows) {
			JsonNode period = row.get("period");
			if (Objects.isNull(period) || !period.isString()) {
				continue;
			}
			try {
				quarters.add(new Quarter(LocalDate.parse(period.asString()),
						decimalAllowingZero(row, "estimate"), decimalAllowingZero(row, "actual")));
			}
			catch (DateTimeParseException ex) {
				// Unreadable period: the quarter cannot be placed, so it is not used.
			}
		}
		return List.copyOf(quarters);
	}

	/**
	 * The currency the provider states a symbol's EPS figures in, or empty when it names none.
	 *
	 * <p>Not the trading currency: a symbol resolved to a home listing quotes its estimate there,
	 * which is how SK Hynix's arrived in won beside dollar figures.
	 */
	public Optional<String> estimateCurrency(String symbol) {
		JsonNode body = get("/stock/profile2?symbol=" + encode(symbol), "profile");
		JsonNode currency = Objects.isNull(body) ? null : body.get("estimateCurrency");
		return Objects.isNull(currency) || !currency.isString()
				|| !StringUtils.hasText(currency.asString())
						? Optional.empty() : Optional.of(currency.asString());
	}

	public Quote quote(String symbol) {
		JsonNode body = get("/quote?symbol=" + encode(symbol), "quote");
		return new Quote(symbol, decimal(body, "c"), decimal(body, "pc"));
	}

	/**
	 * The market-data symbol for an ISIN, or empty when the provider knows nothing.
	 *
	 * <p>Exact, not a name guess: an ISIN identifies one instrument, so the worst outcome is a
	 * listing on a venue this plan cannot quote — never another company's figures.
	 *
	 * <p>Among several listings the first dotless symbol wins. Dotted symbols are venue-suffixed
	 * foreign listings, and the seeded table uses the US-listed form throughout.
	 */
	public Optional<String> symbolForIsin(String isin) {
		JsonNode body = get("/search?q=" + encode(isin), "symbol-search");
		JsonNode rows = Objects.isNull(body) ? null : body.get("result");
		if (Objects.isNull(rows) || !rows.isArray()) {
			return Optional.empty();
		}
		String first = null;
		for (JsonNode row : rows) {
			JsonNode symbol = row.get("symbol");
			if (Objects.isNull(symbol) || !symbol.isString()
					|| !StringUtils.hasText(symbol.asString())) {
				continue;
			}
			if (!symbol.asString().contains(".")) {
				return Optional.of(symbol.asString());
			}
			if (Objects.isNull(first)) {
				first = symbol.asString();
			}
		}
		return Optional.ofNullable(first);
	}

	private JsonNode get(String path, String name) {
		if (!isAvailable()) {
			throw new MarketDataException.MissingApiKey();
		}
		pace();
		this.usage.accept(name);

		// The token is appended here and never stored on the request object anywhere a message
		// could later read it back out.
		String separator = path.contains("?") ? "&" : "?";
		URI uri = URI.create(this.base + path + separator + "token=" + encode(this.apiKey));

		HttpRequest request = HttpRequest.newBuilder(uri)
				.timeout(this.timeout)
				.header("User-Agent", "sc-agent")
				.GET()
				.build();
		try {
			HttpResponse<String> response =
					this.http.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() == 401) {
				throw new MarketDataException.RejectedKey(path);
			}
			if (response.statusCode() == 429 || response.statusCode() / 100 == 5) {
				// Nothing about the symbol: read as a refusal, a provider outage announced lost coverage.
				throw new MarketDataException.Unreachable("HTTP " + response.statusCode() + " from " + path, null);
			}
			if (response.statusCode() / 100 != 2) {
				// `path`, never the full URI — the token is in the query string.
				throw new MarketDataException("HTTP " + response.statusCode() + " from " + path);
			}
			return MAPPER.readTree(response.body());
		}
		catch (IOException ex) {
			throw new MarketDataException.Unreachable("could not reach " + path, ex);
		}
		catch (JacksonException ex) {
			throw new MarketDataException.Unreachable("no JSON came back from " + path, null);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new MarketDataException("interrupted calling " + path, ex);
		}
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

	/**
	 * A row's own reporting date, or null when it carries none this system can read.
	 *
	 * <p>Null rather than a substitute: the date is the entry's identity here, so a row that
	 * cannot say when it is belongs nowhere in the calendar.
	 */
	private static LocalDate date(JsonNode node) {
		JsonNode value = Objects.isNull(node) ? null : node.get("date");
		if (Objects.isNull(value) || !value.isString()) {
			return null;
		}
		try {
			return LocalDate.parse(value.asString());
		}
		catch (DateTimeParseException ex) {
			return null;
		}
	}

	private static BigDecimal decimal(JsonNode node, String field) {
		BigDecimal decimal = decimalAllowingZero(node, field);
		// Finnhub returns 0 for an unknown symbol rather than an error or a null.
		return Objects.nonNull(decimal) && decimal.compareTo(BigDecimal.ZERO) == 0
				? null : decimal;
	}

	/**
	 * For fields where zero is a value, not an absence. A break-even quarter's actual EPS is
	 * exactly 0.00, and mapping it to null left the report never marked as out.
	 */
	private static BigDecimal decimalAllowingZero(JsonNode node, String field) {
		JsonNode value = Objects.isNull(node) ? null : node.get(field);
		if (Objects.isNull(value) || value.isNull() || !value.isNumber()) {
			return null;
		}
		return new BigDecimal(value.asString());
	}
}
