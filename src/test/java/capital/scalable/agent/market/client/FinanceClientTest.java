package capital.scalable.agent.market.client;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import capital.scalable.agent.market.exception.MarketDataException;
import capital.scalable.agent.market.model.ReportTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The API token travels in a query string, so the main risk here is leaking it into a message the
 * user will paste somewhere.
 */
class FinanceClientTest {

	private static final String TOKEN = "super-secret-token-value";

	private static FinanceClient withKey(String key) {
		return new FinanceClient(key, Duration.ofSeconds(2));
	}

	@Nested
	@DisplayName("when no key is configured")
	class NoKey {

		@ParameterizedTest
		@NullAndEmptySource
		@ValueSource(strings = { "   " })
		@DisplayName("the client reports itself unavailable rather than pretending")
		void reportsUnavailable(String key) {
			assertThat(withKey(key).isAvailable()).isFalse();
		}

		@Test
		@DisplayName("a call fails with guidance, not a network error")
		void callFailsWithGuidance() {
			assertThatExceptionOfType(MarketDataException.MissingApiKey.class)
					.isThrownBy(() -> withKey(null).quote("AAPL"))
					.satisfies(ex -> {
						assertThat(ex.getMessage()).contains("FINNHUB_API_KEY");
						// Absence of market data must not read as the whole agent being broken.
						assertThat(ex.getMessage()).contains("continues to work");
					});
		}
	}

	@Nested
	@DisplayName("the token never reaches a message")
	class TokenSafety {

		@Test
		@DisplayName("an unreachable host names the path, never the query string")
		void unreachableHostDoesNotLeak() {
			// The token travels in the query string, so a leaked message is a leaked credential in
			// a log the user later shares. Pointed at a closed local port rather than finnhub: the
			// failure is immediate and deterministic, and the suite sends nothing to a third party.
			//
			// assertThatExceptionOfType, not try/catch — the previous form asserted nothing at all
			// when no exception was thrown, which is how it would have behaved the day the host
			// started resolving.
			FinanceClient client = new FinanceClient(TOKEN, Duration.ofMillis(150),
					"http://127.0.0.1:1/api/v1");

			assertThatExceptionOfType(MarketDataException.class)
					.isThrownBy(() -> client.quote("AAPL"))
					.satisfies(ex -> {
						assertThat(ex.getMessage()).doesNotContain(TOKEN);
						assertThat(stackTraceOf(ex)).doesNotContain(TOKEN);
					});
		}

		@Test
		@DisplayName("a host that never answers is unreachable, not a refusal")
		void unreachableHostIsUnreachable() {
			// The sweep tells the two apart by this type: a refusal needs another listing, this
			// only the next sweep.
			FinanceClient client = new FinanceClient(TOKEN, Duration.ofMillis(150),
					"http://127.0.0.1:1/api/v1");

			assertThatExceptionOfType(MarketDataException.Unreachable.class)
					.isThrownBy(() -> client.quote("AAPL"));
		}

		private static String stackTraceOf(Throwable throwable) {
			StringWriter writer = new StringWriter();
			throwable.printStackTrace(new PrintWriter(writer));
			return writer.toString();
		}
	}

	@Nested
	@DisplayName("requests are paced")
	class Pacing {

		@Test
		@DisplayName("consecutive requests keep the configured distance")
		void consecutiveRequestsArePaced() {
			// A digest pass is ~160 calls against a 60/min cap; unpaced, the tail 429s and those
			// reporters silently vanish. The closed port makes each call fail immediately, so any
			// elapsed time between them is the pacer's — a deterministic lower bound, not a race.
			FinanceClient client = new FinanceClient(TOKEN, Duration.ofMillis(150),
					Duration.ofMillis(120), "http://127.0.0.1:1/api/v1");

			long start = System.nanoTime();
			for (int call = 0; call < 2; call++) {
				assertThatExceptionOfType(MarketDataException.class)
						.isThrownBy(() -> client.quote("AAPL"));
			}
			assertThat(Duration.ofNanos(System.nanoTime() - start))
					.isGreaterThanOrEqualTo(Duration.ofMillis(120));
		}

		@Test
		@DisplayName("a zero interval never sleeps")
		void zeroIntervalNeverSleeps() {
			FinanceClient client = new FinanceClient(TOKEN, Duration.ofMillis(150),
					Duration.ZERO, "http://127.0.0.1:1/api/v1");

			long start = System.nanoTime();
			for (int call = 0; call < 2; call++) {
				assertThatExceptionOfType(MarketDataException.class)
						.isThrownBy(() -> client.quote("AAPL"));
			}
			// Generous: two refused connections take milliseconds even under load; a stray
			// full-second pace would trip. Tighter bounds flake on GC pauses.
			assertThat(Duration.ofNanos(System.nanoTime() - start))
					.isLessThan(Duration.ofMillis(500));
		}
	}

	@Nested
	@DisplayName("an ISIN resolves to the symbol its market data is served under")
	class SymbolLookup {

		private HttpServer server;

		private String reply;

		private FinanceClient client;

		@BeforeEach
		void startFakeProvider() throws IOException {
			this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			this.server.createContext("/", exchange -> {
				byte[] body = this.reply.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().add("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
				exchange.close();
			});
			this.server.start();
			this.client = new FinanceClient(TOKEN, Duration.ofSeconds(2),
					"http://127.0.0.1:" + this.server.getAddress().getPort() + "/api/v1");
		}

		@AfterEach
		void stopFakeProvider() {
			this.server.stop(0);
		}

		@Test
		@DisplayName("a dotless symbol wins over venue-suffixed listings, whatever the order")
		void prefersDotlessSymbol() {
			// The seeded table uses the US-listed form throughout; RHM.DE quotes as nothing on
			// this plan while RNMBY quotes fine, and both are the same company by ISIN.
			this.reply = "{\"count\":2,\"result\":[{\"symbol\":\"RHM.DE\"},{\"symbol\":\"RNMBY\"}]}";

			assertThat(this.client.symbolForIsin("DE0007030009")).hasValue("RNMBY");
		}

		@Test
		@DisplayName("all listings suffixed falls back to the first rather than nothing")
		void fallsBackToFirstListing() {
			this.reply = "{\"count\":2,\"result\":[{\"symbol\":\"RHM.DE\"},{\"symbol\":\"0KFE.L\"}]}";

			assertThat(this.client.symbolForIsin("DE0007030009")).hasValue("RHM.DE");
		}

		@Test
		@DisplayName("a provider that knows nothing yields empty, not a guess")
		void unknownIsinIsEmpty() {
			this.reply = "{\"count\":0,\"result\":[]}";

			assertThat(this.client.symbolForIsin("XX0000000000")).isEmpty();
		}

		@Test
		@DisplayName("without a key the lookup fails like every other call")
		void noKeyFailsWithGuidance() {
			assertThatExceptionOfType(MarketDataException.MissingApiKey.class)
					.isThrownBy(() -> withKey(null).symbolForIsin("US4781601046"));
		}
	}

	@Nested
	@DisplayName("EPS figures carry the currency the provider states them in")
	class EstimateCurrency {

		private HttpServer server;

		private String reply;

		private FinanceClient client;

		@BeforeEach
		void startFakeProvider() throws IOException {
			this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			this.server.createContext("/", exchange -> {
				byte[] body = this.reply.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().add("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
				exchange.close();
			});
			this.server.start();
			this.client = new FinanceClient(TOKEN, Duration.ofSeconds(2),
					"http://127.0.0.1:" + this.server.getAddress().getPort() + "/api/v1");
		}

		@AfterEach
		void stopFakeProvider() {
			this.server.stop(0);
		}

		@Test
		@DisplayName("the estimate currency is read, not the trading one")
		void readsEstimateCurrency() {
			// SKHY resolves to 000660.KS, whose EPS arrives in won.
			this.reply = """
					{"ticker":"000660.KS","currency":"KRW","estimateCurrency":"KRW"}""";

			assertThat(this.client.estimateCurrency("SKHY")).hasValue("KRW");
		}

		@Test
		@DisplayName("a profile naming no estimate currency yields empty")
		void absentIsEmpty() {
			this.reply = "{}";

			assertThat(this.client.estimateCurrency("X")).isEmpty();
		}
	}

	@Nested
	@DisplayName("the day's move is our own arithmetic")
	class Change {

		@Test
		@DisplayName("computed from price and previous close")
		void computesChange() {
			FinanceClient.Quote quote = new FinanceClient.Quote("AAPL",
					new BigDecimal("110"), new BigDecimal("100"));

			assertThat(quote.changePercent()).hasValueSatisfying(pct ->
					assertThat(pct).isEqualByComparingTo("10"));
		}

		@Test
		@DisplayName("a negative move stays negative")
		void negativeMove() {
			assertThat(new FinanceClient.Quote("A", new BigDecimal("90"), new BigDecimal("100"))
					.changePercent()).hasValueSatisfying(pct ->
					assertThat(pct).isEqualByComparingTo("-10"));
		}

		@Test
		@DisplayName("an unknown price or close yields no figure rather than zero")
		void unknownYieldsNothing() {
			assertThat(new FinanceClient.Quote("A", null, new BigDecimal("100")).changePercent())
					.isEmpty();
			assertThat(new FinanceClient.Quote("A", new BigDecimal("100"), null).changePercent())
					.isEmpty();
		}

		@Test
		@DisplayName("a zero previous close yields no figure rather than dividing by zero")
		void zeroCloseYieldsNothing() {
			assertThat(new FinanceClient.Quote("A", new BigDecimal("100"), BigDecimal.ZERO)
					.changePercent()).isEmpty();
		}
	}

	@Nested
	@DisplayName("an earnings span is one request")
	class EarningsSpan {

		private HttpServer server;

		private String reply;

		private int status = 200;

		private final List<String> queries = new ArrayList<>();

		private FinanceClient client;

		@BeforeEach
		void startFakeProvider() throws IOException {
			this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			this.server.createContext("/", exchange -> {
				this.queries.add(exchange.getRequestURI().getQuery());
				byte[] body = this.reply.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().add("Content-Type", "application/json");
				exchange.sendResponseHeaders(this.status, body.length);
				exchange.getResponseBody().write(body);
				exchange.close();
			});
			this.server.start();
			this.client = new FinanceClient(TOKEN, Duration.ofSeconds(2),
					"http://127.0.0.1:" + this.server.getAddress().getPort() + "/api/v1");
		}

		@AfterEach
		void stopFakeProvider() {
			this.server.stop(0);
		}

		@Test
		@DisplayName("a refused key, a rate limit or a provider outage is unreachable, not a refusal of the symbol")
		void outageIsNotARefusal() {
			this.reply = "<html>Bad gateway</html>";
			for (int each : new int[] { 401, 429, 502, 200 }) {
				this.status = each;
				assertThatThrownBy(() -> this.client.earnings("NVDA", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 2)))
						.as("status %d", each).isInstanceOf(MarketDataException.Unreachable.class);
			}
			this.status = 403;
			assertThatThrownBy(() -> this.client.earnings("NVDA", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 2)))
					.isInstanceOf(MarketDataException.class).isNotInstanceOf(MarketDataException.Unreachable.class);
		}

		@Test
		@DisplayName("every entry in the span comes back, each on its own date")
		void everyEntryComesBack() {
			// The whole point of the change: BYDDY really does answer three dates in one call,
			// and the previous single-row read returned the first and discarded the rest.
			this.reply = """
					{"earningsCalendar":[
					  {"symbol":"BYDDY","date":"2026-08-28","epsEstimate":0.6515,"epsActual":null},
					  {"symbol":"BYDDY","date":"2026-08-29","epsEstimate":0.6515,"epsActual":null},
					  {"symbol":"BYDDY","date":"2026-10-28","epsEstimate":1.4039,"epsActual":1.5}]}""";

			List<FinanceClient.Earnings> entries = this.client.earnings("BYDDY",
					LocalDate.of(2026, 8, 19), LocalDate.of(2026, 11, 17));

			assertThat(entries).extracting(FinanceClient.Earnings::date)
					.containsExactly(LocalDate.of(2026, 8, 28), LocalDate.of(2026, 8, 29),
							LocalDate.of(2026, 10, 28));
			// Reported is the presence of an actual, never the date having passed.
			assertThat(entries).extracting(FinanceClient.Earnings::reported)
					.containsExactly(false, false, true);
		}

		@Test
		@DisplayName("the time of day is read from hour, and anything unrecognised is unknown")
		void timeOfDayIsRead() {
			this.reply = """
					{"earningsCalendar":[
					  {"symbol":"X","date":"2026-10-01","hour":"bmo","epsEstimate":1.0},
					  {"symbol":"X","date":"2026-10-02","hour":"dmh","epsEstimate":1.0},
					  {"symbol":"X","date":"2026-10-03","hour":"amc","epsEstimate":1.0},
					  {"symbol":"X","date":"2026-10-04","hour":"","epsEstimate":1.0},
					  {"symbol":"X","date":"2026-10-05","hour":"noon","epsEstimate":1.0},
					  {"symbol":"X","date":"2026-10-06","epsEstimate":1.0}]}""";

			assertThat(this.client.earnings("X", LocalDate.of(2026, 10, 1),
					LocalDate.of(2026, 10, 6)))
					.extracting(FinanceClient.Earnings::time)
					.containsExactly(ReportTime.BEFORE_OPEN, ReportTime.DURING_MARKET,
							ReportTime.AFTER_CLOSE, ReportTime.UNKNOWN, ReportTime.UNKNOWN,
							ReportTime.UNKNOWN);
		}

		@Test
		@DisplayName("a span costs exactly one request, whatever its length")
		void spanCostsOneRequest() {
			// This is the property the horizon's affordability rests on. If it ever became a
			// request per day, a 90-day sweep would silently go back to ninety times the cost.
			this.reply = "{\"earningsCalendar\":[]}";

			this.client.earnings("AVGO", LocalDate.of(2026, 8, 19), LocalDate.of(2026, 11, 17));

			assertThat(this.queries).hasSize(1);
			assertThat(this.queries.get(0))
					.contains("from=2026-08-19").contains("to=2026-11-17");
		}

		@Test
		@DisplayName("a row that cannot say when it is, is skipped rather than misdated")
		void undatedRowIsSkipped() {
			// The date is the entry's identity. Attributing an undated row to the range asked for
			// would invent a reporting date, which is exactly what must never reach the user.
			this.reply = """
					{"earningsCalendar":[
					  {"symbol":"X","epsEstimate":1.0,"epsActual":null},
					  {"symbol":"X","date":"not-a-date","epsEstimate":1.0,"epsActual":null},
					  {"symbol":"X","date":"2026-09-02","epsEstimate":2.0,"epsActual":null}]}""";

			assertThat(this.client.earnings("X", LocalDate.of(2026, 9, 1),
					LocalDate.of(2026, 9, 30)))
					.extracting(FinanceClient.Earnings::date)
					.containsExactly(LocalDate.of(2026, 9, 2));
		}

		@Test
		@DisplayName("an empty span is absence, not failure")
		void emptySpanIsAbsence() {
			this.reply = "{\"earningsCalendar\":[]}";

			assertThat(this.client.earnings("AVGO", LocalDate.of(2026, 8, 19),
					LocalDate.of(2026, 11, 17))).isEmpty();
		}

		@Test
		@DisplayName("the single-day form asks for that day on both sides of the range")
		void singleDayFormStillWorks() {
			this.reply = """
					{"earningsCalendar":[
					  {"symbol":"ADI","date":"2026-08-19","epsEstimate":3.3681,"epsActual":null}]}""";

			assertThat(this.client.earnings("ADI", LocalDate.of(2026, 8, 19)))
					.hasValueSatisfying(entry ->
							assertThat(entry.date()).isEqualTo(LocalDate.of(2026, 8, 19)));
			assertThat(this.queries.get(0))
					.contains("from=2026-08-19").contains("to=2026-08-19");
		}

		@Test
		@DisplayName("a refused symbol still raises, and still does not leak the token")
		void refusedSymbolRaises() {
			// Six followed symbols answer 403 permanently on the free tier. That has to stay an
			// exception the sweep can count, not an empty span it would mistake for "not reporting".
			this.status = 403;
			this.reply = "{\"error\":\"You don't have access to this resource.\"}";

			assertThatExceptionOfType(MarketDataException.class)
					.isThrownBy(() -> this.client.earnings("6088.HK", LocalDate.of(2026, 8, 19),
							LocalDate.of(2026, 11, 17)))
					.satisfies(ex -> {
						assertThat(ex.getMessage()).contains("403");
						assertThat(ex.getMessage()).doesNotContain(TOKEN);
					});
		}
	}
}
