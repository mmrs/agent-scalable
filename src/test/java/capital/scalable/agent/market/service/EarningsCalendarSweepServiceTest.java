package capital.scalable.agent.market.service;

import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import java.math.BigDecimal;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.market.exception.MarketDataException;
import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.market.repository.EarningsCalendarDocumentRepository;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Entry;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Refresh;
import capital.scalable.agent.market.repository.EarningsHistoryDocumentRepository;
import capital.scalable.agent.market.repository.EarningsHistoryRepository;
import capital.scalable.agent.market.repository.EarningsRefreshDocumentRepository;
import capital.scalable.agent.market.repository.MongoEarningsCalendarRepository;
import capital.scalable.agent.market.repository.MongoEarningsHistoryRepository;
import capital.scalable.agent.market.service.EarningsCalendarSweepService.Swept;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The sweep against a real database and a stubbed provider.
 *
 * <p>What is under test is the sync asymmetry: ahead of today the provider is authoritative and a
 * date it stops carrying must go, while behind today its silence means only that it has forgotten.
 *
 * <p>Getting that backwards is invisible in a single run; it shows up as history quietly erasing
 * itself a week after each report.
 */
@DisplayName("the earnings calendar sweep")
class EarningsCalendarSweepServiceTest {

	private static final String DATABASE = "agent_earnings_sweep_test";

	private static final LocalDate TODAY = LocalDate.of(2026, 8, 19);

	private static final Clock CLOCK =
			Clock.fixed(Instant.parse("2026-08-19T06:00:00Z"), ZoneOffset.UTC);

	private static MongoTestSupport.Handle mongo;

	private static MongoEarningsHistoryRepository history;

	private static MongoEarningsCalendarRepository calendar;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		calendar = new MongoEarningsCalendarRepository(
				mongo.repository(EarningsCalendarDocumentRepository.class),
				mongo.repository(EarningsRefreshDocumentRepository.class));
		history = new MongoEarningsHistoryRepository(
				mongo.repository(EarningsHistoryDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.emptyDatabase();
	}

	/** A provider whose answers the test dictates, recording exactly what it was asked. */
	private static final class StubProvider extends FinanceClient {

		private final Map<String, List<FinanceClient.Earnings>> answers = new HashMap<>();

		private final List<String> refuse = new ArrayList<>();

		private final List<String> unreachable = new ArrayList<>();

		private final List<String> asked = new ArrayList<>();

		private final List<String> spans = new ArrayList<>();

		private final Map<String, List<FinanceClient.Quarter>> quarters = new HashMap<>();

		private final List<String> askedQuarters = new ArrayList<>();

		private final List<String> refuseQuarters = new ArrayList<>();

		private final Map<String, String> currencies = new HashMap<>();

		private final List<String> askedCurrency = new ArrayList<>();

		private final List<String> refuseCurrency = new ArrayList<>();

		StubProvider() {
			super("key", Duration.ofSeconds(1));
		}

		@Override
		public boolean isAvailable() {
			return true;
		}

		@Override
		public List<FinanceClient.Earnings> earnings(String symbol, LocalDate from, LocalDate to) {
			this.asked.add(symbol);
			this.spans.add(from + ".." + to);
			if (this.rejectsKey) {
				throw new MarketDataException.RejectedKey("/calendar/earnings");
			}
			if (this.refuse.contains(symbol)) {
				throw new MarketDataException("HTTP 403 from /calendar/earnings");
			}
			if (this.unreachable.contains(symbol)) {
				throw new MarketDataException.Unreachable("could not reach /calendar/earnings",
						new HttpTimeoutException("request timed out"));
			}
			return this.answers.getOrDefault(symbol, List.of());
		}

		private boolean rejectsKey;

		@Override
		public Optional<String> estimateCurrency(String symbol) {
			this.askedCurrency.add(symbol);
			if (this.refuseCurrency.contains(symbol)) {
				throw new MarketDataException("HTTP 403 from /stock/profile2");
			}
			return Optional.ofNullable(this.currencies.get(symbol));
		}

		@Override
		public List<FinanceClient.Quarter> quarters(String symbol) {
			this.askedQuarters.add(symbol);
			if (this.refuseQuarters.contains(symbol)) {
				throw new MarketDataException("HTTP 403 from /stock/earnings");
			}
			return this.quarters.getOrDefault(symbol, List.of());
		}
	}

	/** An instrument declared not to report, as an ETF is. */
	private static final class NonReporter extends FollowedSymbolsService {

		NonReporter() {
			super(null, null, null);
		}

		@Override
		public Resolution resolve() {
			// What the flag produces: the fund leaves the fetched set, and is named as excluded
			// rather than vanishing — excluded-by-design is not the same answer as refused.
			return new Resolution(List.of(new Followed("US1", "A Holding", "AAPL")),
					List.of("SCWX.L"));
		}
	}

	/** The followed set, dictated rather than resolved from a broker snapshot. */
	private static final class StubFollowed extends FollowedSymbolsService {

		private final List<Followed> followed;

		StubFollowed(String... symbols) {
			super(null, null, null);
			this.followed = List.of(symbols).stream()
					.map(symbol -> new Followed("ISIN-" + symbol, symbol + " Inc", symbol))
					.toList();
		}

		@Override
		public Resolution resolve() {
			return new Resolution(this.followed, List.of());
		}
	}

	private static EarningsProperties settings() {
		return new EarningsProperties(true, List.of(), List.of(), null,
				BigDecimal.ZERO, true, true,
				new EarningsProperties.CalendarProperties(Duration.ofDays(90),
						Duration.ofDays(1825), Duration.ofDays(7), Duration.ofHours(24),
						Duration.ofHours(36), Duration.ofDays(45),
						Duration.ofDays(75), Duration.ofDays(120)));
	}

	private static EarningsCalendarSweepService sweepWith(StubProvider provider,
			StubFollowed followed) {
		return new EarningsCalendarSweepService(provider, followed, calendar, history, settings(), InstrumentSettings.of(), CLOCK);
	}

	private static FinanceClient.Earnings entry(String symbol, LocalDate date, String estimate,
			String actual) {
		return new FinanceClient.Earnings(symbol, date, Objects.nonNull(actual),
				new BigDecimal(estimate), Objects.isNull(actual) ? null : new BigDecimal(actual));
	}

	private static List<LocalDate> datesOf(String symbol) {
		return calendar.inRange(LocalDate.of(2000, 1, 1), LocalDate.of(2100, 1, 1)).stream()
				.filter(stored -> stored.symbol().equals(symbol))
				.map(Entry::date)
				.toList();
	}

	@Test
	@DisplayName("one request per symbol, whatever the horizon's length")
	void oneRequestPerSymbol() {
		// The property the whole horizon rests on. If this ever became a request per day, a
		// ninety-day sweep would silently cost ninety times what it does.
		StubProvider provider = new StubProvider();
		StubFollowed followed = new StubFollowed("AVGO", "META", "XIACY");

		sweepWith(provider, followed).sweep();

		assertThat(provider.asked).containsExactly("AVGO", "META", "XIACY");
		assertThat(provider.spans)
				.as("the span asked for must run from settle-back to horizon, in one call")
				.containsOnly("2026-08-12..2026-11-17");
	}

	@Test
	@DisplayName("the EPS currency is stored with each entry, and asked for once per symbol")
	void epsCurrencyIsStored() {
		// SK Hynix's estimate arrived in won and was shown bare beside dollar figures.
		StubProvider provider = new StubProvider();
		provider.currencies.put("SKHY", "KRW");
		provider.answers.put("SKHY", List.of(
				entry("SKHY", LocalDate.of(2026, 10, 27), "84254.5384", null),
				entry("SKHY", LocalDate.of(2027, 1, 28), "90000", null)));
		StubFollowed followed = new StubFollowed("SKHY");

		sweepWith(provider, followed).sweep();
		sweepWith(provider, followed).sweep();

		assertThat(calendar.inRange(LocalDate.of(2026, 1, 1), LocalDate.of(2028, 1, 1)))
				.extracting(Entry::epsCurrency)
				.containsOnly("KRW");
		assertThat(provider.askedCurrency)
				.as("a stored currency is reused, not asked for again every sweep")
				.containsExactly("SKHY");
	}

	@Test
	@DisplayName("a symbol with no dates costs no currency lookup")
	void noDatesNoCurrencyLookup() {
		StubProvider provider = new StubProvider();

		sweepWith(provider, new StubFollowed("META")).sweep();

		assertThat(provider.askedCurrency).isEmpty();
	}

	@Test
	@DisplayName("a refused currency lookup leaves the figure unlabelled, never the date missing")
	void refusedCurrencyKeepsTheDate() {
		StubProvider provider = new StubProvider();
		provider.refuseCurrency.add("META");
		provider.answers.put("META", List.of(entry("META", LocalDate.of(2026, 10, 27), "6.9", null)));

		sweepWith(provider, new StubFollowed("META")).sweep();

		assertThat(calendar.inRange(LocalDate.of(2026, 10, 27), LocalDate.of(2026, 10, 27)))
				.singleElement()
				.satisfies(stored -> assertThat(stored.epsCurrency()).isNull());
	}

	@Test
	@DisplayName("a refused symbol does not abort the sweep, and is named in the marker")
	void refusedSymbolDoesNotAbort() {
		// Six symbols answer 403 permanently on the free tier, so a partial sweep is the steady
		// state. Treating it as an outage would mark the calendar stale for ever.
		StubProvider provider = new StubProvider();
		provider.refuse.add("6088.HK");
		provider.answers.put("META", List.of(entry("META", LocalDate.of(2026, 10, 27), "6.9", null)));
		StubFollowed followed = new StubFollowed("6088.HK", "META");

		sweepWith(provider, followed).sweep();

		assertThat(datesOf("META")).containsExactly(LocalDate.of(2026, 10, 27));
		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh -> {
			assertThat(refresh.symbolsSwept()).isEqualTo(2);
			assertThat(refresh.symbolsFailed()).isEqualTo(1);
			assertThat(refresh.failedSymbols())
					.as("a count alone hides which coverage is missing")
					.containsExactly("6088.HK");
		});
	}

	@Test
	@DisplayName("a sweep records which swept symbols were held")
	void heldSymbolsRecorded() {
		FollowedSymbolsService split = new FollowedSymbolsService(null, null, null) {
			@Override
			public Resolution resolve() {
				return new Resolution(List.of(new Followed("US1", "Apple", "AAPL", true),
						new Followed("US2", "ASML", "ASML", false)), List.of());
			}
		};

		new EarningsCalendarSweepService(new StubProvider(), split, calendar, history, settings(),
				InstrumentSettings.of(), CLOCK).sweep();

		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh -> {
			assertThat(refresh.sweptSymbols()).containsExactly("AAPL", "ASML");
			assertThat(refresh.knowsHeld()).isTrue();
			assertThat(refresh.heldSymbols()).containsExactly("AAPL");
		});
	}

	@Test
	@DisplayName("a sweep that fails at the portfolio read leaves the last record in place")
	void failedSweepKeepsHeld() {
		calendar.writeRefresh(new Refresh(Instant.parse("2026-08-18T06:00:00Z"), 1, 0, List.of(),
				List.of("AAPL"), TODAY.plusDays(90), List.of(), List.of("AAPL")));
		FollowedSymbolsService expired = new FollowedSymbolsService(null, null, null) {
			@Override
			public Resolution resolve() {
				throw new IllegalStateException("No valid Scalable session");
			}
		};

		assertThatThrownBy(() -> new EarningsCalendarSweepService(
				new StubProvider(), expired, calendar, history, settings(), InstrumentSettings.of(), CLOCK)
				.sweep());

		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh ->
				assertThat(refresh.heldSymbols()).containsExactly("AAPL"));
	}

	@Test
	@DisplayName("the provider's time of day is stored with the entry")
	void timeOfDayIsStored() {
		StubProvider provider = new StubProvider();
		provider.answers.put("META", List.of(new FinanceClient.Earnings("META",
				LocalDate.of(2026, 10, 27), false, new BigDecimal("6.9"), null,
				ReportTime.AFTER_CLOSE)));

		sweepWith(provider, new StubFollowed("META")).sweep();

		assertThat(calendar.inRange(TODAY, TODAY.plusDays(90)))
				.singleElement().extracting(Entry::time).isEqualTo(ReportTime.AFTER_CLOSE);
	}

	@Test
	@DisplayName("a moved future date leaves no phantom behind")
	void movedFutureDateLeavesNoPhantom() {
		// Without replacement the old row survives, passes, and is then preserved by retention —
		// answering "last reported 02.09" about a day on which nothing happened.
		StubProvider first = new StubProvider();
		first.answers.put("AVGO", List.of(entry("AVGO", LocalDate.of(2026, 9, 2), "3.3", null)));
		sweepWith(first, new StubFollowed("AVGO")).sweep();

		StubProvider moved = new StubProvider();
		moved.answers.put("AVGO", List.of(entry("AVGO", LocalDate.of(2026, 9, 9), "3.3", null)));
		sweepWith(moved, new StubFollowed("AVGO")).sweep();

		assertThat(datesOf("AVGO")).containsExactly(LocalDate.of(2026, 9, 9));
	}

	@Test
	@DisplayName("a passed entry survives the provider forgetting it")
	void passedEntrySurvivesBeingForgotten() {
		// The provider drops past entries within weeks, so a report a month old returns nothing
		// from its calendar. If absence deleted past rows, the settle-back pass would erase each
		// reporting date days after recording it.
		calendar.upsert(List.of(new Entry("XIACY", "ISIN-XIACY", "XIACY Inc", LocalDate.of(2026, 8, 18),
				new BigDecimal("0.23"), new BigDecimal("0.24"), Instant.parse("2026-08-18T06:00:00Z"))));

		StubProvider forgetful = new StubProvider();
		sweepWith(forgetful, new StubFollowed("XIACY")).sweep();

		assertThat(datesOf("XIACY"))
				.as("the record of when a name reported is built precisely from what the "
						+ "provider drops")
				.containsExactly(LocalDate.of(2026, 8, 18));
	}

	@Test
	@DisplayName("a refused key ends the sweep at the first symbol and marks nothing as swept")
	void aRefusedKeyEndsTheSweep() {
		StubProvider provider = new StubProvider();
		provider.rejectsKey = true;

		assertThatThrownBy(() -> sweepWith(provider, new StubFollowed("UNH", "META")).sweep())
				.isInstanceOf(MarketDataException.RejectedKey.class);

		assertThat(provider.asked).hasSize(1);
		assertThat(calendar.readRefresh()).isEmpty();
	}

	@Test
	@DisplayName("an unreachable symbol is recorded apart from the refused, and keeps its dates")
	void unreachableSymbolIsNotRefused() {
		// UNH timed out once on 24.10.2026 and was reported as refused by the provider, which
		// pointed at changing its symbol when the next sweep was all it needed.
		calendar.upsert(List.of(new Entry("UNH", "ISIN-UNH", "UNH Inc", LocalDate.of(2026, 11, 5),
				new BigDecimal("1.0"), null, Instant.parse("2026-08-18T06:00:00Z"))));
		calendar.writeRefresh(new EarningsCalendarRepository.Refresh(Instant.parse("2026-08-18T06:00:00Z"), 1, 0,
				List.of(), List.of("UNH"), LocalDate.of(2026, 11, 5), List.of()));
		StubProvider provider = new StubProvider();
		provider.unreachable.add("UNH");
		provider.refuse.add("6088.HK");

		Swept swept = sweepWith(provider, new StubFollowed("UNH", "6088.HK", "META")).sweep();

		assertThat(swept.newlyFailed()).containsExactly("6088.HK");
		assertThat(swept.unreachable()).containsExactly("UNH");
		assertThat(swept.symbols()).isEqualTo(1);
		assertThat(datesOf("UNH")).containsExactly(LocalDate.of(2026, 11, 5));
		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh -> {
			assertThat(refresh.failedSymbols()).containsExactly("6088.HK");
			assertThat(refresh.symbolsFailed()).isEqualTo(1);
			assertThat(refresh.unreachableSymbols()).containsExactly("UNH");
			assertThat(refresh.coveredTo()).as("its stored date stays readable").isEqualTo(LocalDate.of(2026, 11, 5));
		});
	}

	@Test
	@DisplayName("a sweep that reached nothing leaves the marker alone, so the next tick retries")
	void outageLeavesTheMarker() {
		StubProvider provider = new StubProvider();
		provider.answers.put("META", List.of(entry("META", LocalDate.of(2026, 10, 27), "6.9", null)));
		sweepWith(provider, new StubFollowed("META")).sweep();
		Instant before = calendar.readRefresh().orElseThrow().completedAt();

		StubProvider down = new StubProvider();
		down.unreachable.add("META");
		new EarningsCalendarSweepService(down, new StubFollowed("META"), calendar, history,
				settings(), InstrumentSettings.of(), Clock.offset(CLOCK, Duration.ofHours(25)))
				.sweep();

		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh -> {
			assertThat(refresh.completedAt()).isEqualTo(before);
			assertThat(refresh.unreachableSymbols()).isEmpty();
		});
		assertThat(datesOf("META")).containsExactly(LocalDate.of(2026, 10, 27));
	}

	@Test
	@DisplayName("a refused symbol loses nothing it already had")
	void refusedSymbolLosesNothing() {
		// A failed lookup carries no information about what the provider holds, so reading its
		// silence as cancellation would empty the symbol on the first sweep after a 403.
		calendar.upsert(List.of(new Entry("6088.HK", "ISIN-6088.HK", "6088.HK Inc", LocalDate.of(2026, 11, 5),
				new BigDecimal("1.0"), null, Instant.parse("2026-08-18T06:00:00Z"))));

		StubProvider provider = new StubProvider();
		provider.refuse.add("6088.HK");
		sweepWith(provider, new StubFollowed("6088.HK")).sweep();

		assertThat(datesOf("6088.HK")).containsExactly(LocalDate.of(2026, 11, 5));
	}

	@Test
	@DisplayName("a revised estimate overwrites in place rather than duplicating")
	void revisedEstimateOverwrites() {
		StubProvider first = new StubProvider();
		first.answers.put("META", List.of(entry("META", LocalDate.of(2026, 10, 27), "6.80", null)));
		sweepWith(first, new StubFollowed("META")).sweep();

		StubProvider revised = new StubProvider();
		revised.answers.put("META", List.of(entry("META", LocalDate.of(2026, 10, 27), "6.95", null)));
		sweepWith(revised, new StubFollowed("META")).sweep();

		List<Entry> stored = calendar.inRange(TODAY, TODAY.plusDays(90));
		assertThat(stored).hasSize(1);
		assertThat(stored.get(0).epsEstimate()).isEqualByComparingTo("6.95");
	}

	@Test
	@DisplayName("both of two adjacent dates survive a sweep")
	void adjacentDatesSurvive() {
		StubProvider provider = new StubProvider();
		provider.answers.put("BYDDY", List.of(
				entry("BYDDY", LocalDate.of(2026, 10, 28), "1.40", null),
				entry("BYDDY", LocalDate.of(2026, 10, 29), "1.40", null)));

		sweepWith(provider, new StubFollowed("BYDDY")).sweep();

		assertThat(datesOf("BYDDY"))
				.containsExactly(LocalDate.of(2026, 10, 28), LocalDate.of(2026, 10, 29));
	}

	@Test
	@DisplayName("the near refresh asks only about names dated in its window")
	void nearRefreshIsNarrow() {
		// The reason it is affordable before every digest pass: two or three names, not ninety.
		calendar.upsert(List.of(
				new Entry("XIACY", "ISIN-XIACY", "XIACY Inc", LocalDate.of(2026, 8, 18), new BigDecimal("0.23"), null,
						Instant.parse("2026-08-18T06:00:00Z")),
				new Entry("META", "ISIN-META", "META Inc", LocalDate.of(2026, 10, 27), new BigDecimal("6.9"), null,
						Instant.parse("2026-08-18T06:00:00Z"))));

		StubProvider provider = new StubProvider();
		sweepWith(provider, new StubFollowed("XIACY", "META", "AVGO")).refreshNear();

		assertThat(provider.asked).containsExactly("XIACY");
		assertThat(provider.spans).containsExactly("2026-08-12..2026-08-19");
	}

	@Test
	@DisplayName("the near refresh turns a pending entry into a reported one")
	void nearRefreshFillsTheActual() {
		// An actual EPS is published after the reporting date, never with it. Without this the
		// digest could not card the same company pending in the morning and reported at night.
		calendar.upsert(List.of(new Entry("XIACY", "ISIN-XIACY", "XIACY Inc", LocalDate.of(2026, 8, 18),
				new BigDecimal("0.23"), null, Instant.parse("2026-08-18T06:00:00Z"))));

		StubProvider provider = new StubProvider();
		provider.answers.put("XIACY",
				List.of(entry("XIACY", LocalDate.of(2026, 8, 18), "0.23", "0.24")));
		sweepWith(provider, new StubFollowed("XIACY")).refreshNear();

		assertThat(calendar.latestOnOrBefore("ISIN-XIACY", TODAY)).hasValueSatisfying(latest -> {
			assertThat(latest.reported()).isTrue();
			assertThat(latest.epsActual()).isEqualByComparingTo("0.24");
		});
	}

	@Test
	@DisplayName("the near refresh does not stamp the freshness marker")
	void nearRefreshDoesNotStampFreshness() {
		// Otherwise a full sweep that had been failing for days would hide behind it, and the
		// calendar would report a confidence it had not earned.
		calendar.upsert(List.of(new Entry("XIACY", "ISIN-XIACY", "XIACY Inc", LocalDate.of(2026, 8, 18),
				new BigDecimal("0.23"), null, Instant.parse("2026-08-18T06:00:00Z"))));

		StubProvider provider = new StubProvider();
		sweepWith(provider, new StubFollowed("XIACY")).refreshNear();

		assertThat(calendar.readRefresh())
				.as("only a full sweep may say the calendar has been verified")
				.isEmpty();
	}

	@Test
	@DisplayName("the near refresh never removes a future date it did not ask about")
	void nearRefreshLeavesTheFutureAlone() {
		// It asked only about the window behind today, so it knows nothing about the future and
		// must not act as though it did.
		calendar.upsert(List.of(
				new Entry("XIACY", "ISIN-XIACY", "XIACY Inc", LocalDate.of(2026, 8, 18), new BigDecimal("0.23"), null,
						Instant.parse("2026-08-18T06:00:00Z")),
				new Entry("XIACY", "ISIN-XIACY", "XIACY Inc", LocalDate.of(2026, 11, 16), new BigDecimal("0.24"), null,
						Instant.parse("2026-08-18T06:00:00Z"))));

		StubProvider provider = new StubProvider();
		provider.answers.put("XIACY",
				List.of(entry("XIACY", LocalDate.of(2026, 8, 18), "0.23", "0.24")));
		sweepWith(provider, new StubFollowed("XIACY")).refreshNear();

		assertThat(datesOf("XIACY"))
				.containsExactly(LocalDate.of(2026, 8, 18), LocalDate.of(2026, 11, 16));
	}

	@Test
	@DisplayName("without a key the sweep is a state, not a failure")
	void noKeyIsAState() {
		FinanceClient keyless = new FinanceClient(null, Duration.ofSeconds(1));
		EarningsCalendarSweepService sweep = new EarningsCalendarSweepService(keyless,
				new StubFollowed("AVGO"), calendar, history, settings(), InstrumentSettings.of(), CLOCK);

		assertThat(sweep.sweep().reason()).contains("no market-data API key");
		assertThat(calendar.readRefresh())
				.as("a sweep that could not run must not claim the calendar was verified")
				.isEmpty();
	}

	@Test
	@DisplayName("a report rescheduled on the day it was due leaves no phantom")
	void rescheduleOnTheDueDayLeavesNoPhantom() {
		// Withdrawal bounded to dates strictly after today would leave the old row for ever when a
		// move is announced on the due date, and "last reported" would answer with it.
		StubProvider first = new StubProvider();
		first.answers.put("AVGO", List.of(entry("AVGO", TODAY, "3.3", null)));
		sweepWith(first, new StubFollowed("AVGO")).sweep();

		StubProvider moved = new StubProvider();
		moved.answers.put("AVGO", List.of(entry("AVGO", LocalDate.of(2026, 9, 16), "3.3", null)));
		sweepWith(moved, new StubFollowed("AVGO")).sweep();

		assertThat(datesOf("AVGO")).containsExactly(LocalDate.of(2026, 9, 16));
		assertThat(calendar.latestOnOrBefore("ISIN-AVGO", TODAY))
				.as("a day the name did not report must not answer as its last report")
				.isEmpty();
	}

	private static FinanceClient.Quarter quarter(String period, String estimate, String actual) {
		return new FinanceClient.Quarter(LocalDate.parse(period), new BigDecimal(estimate),
				new BigDecimal(actual));
	}

	/** One passed, unconfirmed row, as an earlier sweep left it. */
	private static void storedPassed(String symbol, LocalDate date, String estimate, String actual) {
		calendar.upsert(List.of(new Entry(symbol, "ISIN-" + symbol, symbol + " Inc", date,
				new BigDecimal(estimate), Objects.isNull(actual) ? null : new BigDecimal(actual),
				Instant.parse("2026-08-01T06:00:00Z"))));
	}

	@Test
	@DisplayName("a date moved after it had passed leaves no phantom behind")
	void datePassedThenMovedLeavesNoPhantom() {
		// BP, October 2026: dated 13.10, still returned on 15.10, then moved to 30.10 with the
		// same estimate. The from-today withdrawal never saw the old row, so the reaction report
		// measured a day on which nothing was published.
		storedPassed("BP", LocalDate.of(2026, 8, 10), "0.4236", null);

		StubProvider moved = new StubProvider();
		moved.answers.put("BP", List.of(entry("BP", LocalDate.of(2026, 8, 27), "0.4236", null)));
		sweepWith(moved, new StubFollowed("BP")).sweep();

		assertThat(datesOf("BP")).containsExactly(LocalDate.of(2026, 8, 27));
		assertThat(calendar.latestOnOrBefore("ISIN-BP", TODAY))
				.as("a day the name did not report must not answer as its last report")
				.isEmpty();
	}

	@Test
	@DisplayName("a passed date moved to a later one is withdrawn even when the estimate was revised")
	void passedDateWithARevisedEstimateIsWithdrawn() {
		// Matching on the estimate left the ghost for good on the first revision of the consensus.
		storedPassed("BP", LocalDate.of(2026, 8, 10), "0.4236", null);

		StubProvider next = new StubProvider();
		next.answers.put("BP", List.of(entry("BP", LocalDate.of(2026, 8, 27), "0.4250", null)));
		sweepWith(next, new StubFollowed("BP")).sweep();

		assertThat(datesOf("BP")).containsExactly(LocalDate.of(2026, 8, 27));
	}

	@Test
	@DisplayName("a passed date stays when the matching one is beyond moved-within")
	void passedDateBeyondTheSpanStays() {
		// Forty-six days on: far enough to be the next report rather than this one moved.
		storedPassed("BP", LocalDate.of(2026, 8, 10), "0.4236", null);

		StubProvider next = new StubProvider();
		next.answers.put("BP", List.of(entry("BP", LocalDate.of(2026, 9, 25), "0.4236", null)));
		sweepWith(next, new StubFollowed("BP")).sweep();

		assertThat(datesOf("BP"))
				.containsExactly(LocalDate.of(2026, 8, 10), LocalDate.of(2026, 9, 25));
	}

	@Test
	@DisplayName("a passed date with an actual is never read as moved")
	void passedDateWithAnActualStays() {
		storedPassed("BP", LocalDate.of(2026, 8, 10), "0.4236", "0.45");

		StubProvider next = new StubProvider();
		next.answers.put("BP", List.of(entry("BP", LocalDate.of(2026, 8, 27), "0.4236", null)));
		sweepWith(next, new StubFollowed("BP")).sweep();

		assertThat(datesOf("BP"))
				.containsExactly(LocalDate.of(2026, 8, 10), LocalDate.of(2026, 8, 27));
	}

	@Test
	@DisplayName("a passed date the provider still returns is not read as moved")
	void passedDateStillReturnedStays() {
		storedPassed("BP", LocalDate.of(2026, 8, 14), "0.4236", null);

		StubProvider both = new StubProvider();
		both.answers.put("BP", List.of(entry("BP", LocalDate.of(2026, 8, 14), "0.4236", null),
				entry("BP", LocalDate.of(2026, 8, 27), "0.4236", null)));
		sweepWith(both, new StubFollowed("BP")).sweep();

		assertThat(datesOf("BP"))
				.containsExactly(LocalDate.of(2026, 8, 14), LocalDate.of(2026, 8, 27));
	}

	@Test
	@DisplayName("a passed date with no actual is filled from the quarter it covers")
	void missingActualFilledFromQuarters() {
		// Adyen, August 2026: the calendar never carried the ADR's actual, the quarters did.
		storedPassed("ADYEY", LocalDate.of(2026, 8, 13), "17.1798", null);
		StubProvider provider = new StubProvider();
		provider.quarters.put("ADYEY", List.of(
				quarter("2026-06-30", "17.1765", "17.18"), quarter("2025-12-31", "18.395", "18.4")));

		sweepWith(provider, new StubFollowed("ADYEY")).sweep();

		assertThat(calendar.latestOnOrBefore("ISIN-ADYEY", TODAY))
				.hasValueSatisfying(entry -> assertThat(entry.epsActual())
						.isEqualByComparingTo("17.18"));
		assertThat(provider.askedQuarters).containsExactly("ADYEY");
	}

	@Test
	@DisplayName("a quarter that ended more than report-lag before the date fills nothing")
	void staleQuarterFillsNothing() {
		// BP's ghost: dated 105 days after the last quarter the provider holds. Filling it would
		// stamp the previous report's figure on a day nothing was published.
		storedPassed("BP", LocalDate.of(2026, 8, 13), "0.4236", null);
		StubProvider provider = new StubProvider();
		provider.quarters.put("BP", List.of(quarter("2026-05-01", "0.40", "0.41")));

		sweepWith(provider, new StubFollowed("BP")).sweep();

		assertThat(calendar.latestOnOrBefore("ISIN-BP", TODAY))
				.hasValueSatisfying(entry -> assertThat(entry.epsActual()).isNull());
	}

	@Test
	@DisplayName("a quarter another reported date already claims is not reused")
	void claimedQuarterIsNotReused() {
		// TSM, October 2026: a stale 14.10 beside the real 15.10. Filling both would make the
		// earlier one win the reaction report's tie-break.
		storedPassed("TSM", LocalDate.of(2026, 8, 14), "28.97", null);
		storedPassed("TSM", LocalDate.of(2026, 8, 15), "29.24", "29.80");
		StubProvider provider = new StubProvider();
		provider.quarters.put("TSM", List.of(quarter("2026-06-30", "29.24", "29.80")));

		sweepWith(provider, new StubFollowed("TSM")).sweep();

		assertThat(calendar.inRange(LocalDate.of(2026, 8, 14), LocalDate.of(2026, 8, 14)))
				.singleElement().satisfies(entry -> assertThat(entry.epsActual()).isNull());
	}

	@Test
	@DisplayName("an unfillable date has its quarters asked for once a day, not every sweep")
	void unfillableDateAskedOncePerDay() {
		storedPassed("DLVHF", LocalDate.of(2026, 8, 13), "0.10", null);
		StubProvider provider = new StubProvider();

		sweepWith(provider, new StubFollowed("DLVHF")).sweep();
		sweepWith(provider, new StubFollowed("DLVHF")).sweep();

		assertThat(provider.askedQuarters).containsExactly("DLVHF");
	}

	@Test
	@DisplayName("a date older than backfill-within is not asked about")
	void oldDateIsNotBackfilled() {
		storedPassed("ADYEY", LocalDate.of(2026, 4, 1), "17.0", null);
		StubProvider provider = new StubProvider();
		provider.quarters.put("ADYEY", List.of(quarter("2026-03-31", "17.0", "17.1")));

		sweepWith(provider, new StubFollowed("ADYEY")).sweep();

		assertThat(provider.askedQuarters).isEmpty();
	}

	@Test
	@DisplayName("a report already published is kept even when the provider stops carrying it")
	void publishedReportSurvivesWithdrawal() {
		StubProvider first = new StubProvider();
		first.answers.put("XIACY", List.of(entry("XIACY", TODAY, "0.23", "0.24")));
		sweepWith(first, new StubFollowed("XIACY")).sweep();

		StubProvider silent = new StubProvider();
		sweepWith(silent, new StubFollowed("XIACY")).sweep();

		assertThat(datesOf("XIACY")).containsExactly(TODAY);
	}

	@Test
	@DisplayName("a name that leaves the followed set loses its future and keeps its past")
	void unfollowedNameIsRetired() {
		StubProvider held = new StubProvider();
		held.answers.put("CRM", List.of(
				entry("CRM", LocalDate.of(2026, 6, 3), "2.0", "2.1"),
				entry("CRM", LocalDate.of(2026, 9, 30), "3.3", null)));
		sweepWith(held, new StubFollowed("CRM")).sweep();

		// Sold: the next sweep no longer follows it, so nothing would ever revisit 30.09.
		sweepWith(new StubProvider(), new StubFollowed("META")).sweep();

		assertThat(datesOf("CRM")).containsExactly(LocalDate.of(2026, 6, 3));
	}

	@Test
	@DisplayName("entries are written before anything is removed")
	void entriesAreWrittenBeforeRemoval() {
		// The other order deletes every symbol's forward dates and then loses them all if the one
		// bulk write fails. Written per symbol, a failure costs only the symbol it happened on.
		StubProvider failing = new StubProvider();
		failing.answers.put("META", List.of(entry("META", LocalDate.of(2026, 10, 27), "6.9", null)));
		failing.refuse.add("AVGO");

		sweepWith(failing, new StubFollowed("META", "AVGO")).sweep();

		assertThat(datesOf("META")).containsExactly(LocalDate.of(2026, 10, 27));
	}

	@Test
	@DisplayName("only a newly refused symbol counts as newly failed")
	void onlyNewRefusalsAreReported() {
		// The six standing refusals are a known plan limitation. Reporting them every day would
		// train the reader to ignore the one message that matters.
		StubProvider first = new StubProvider();
		first.refuse.add("6088.HK");
		sweepWith(first, new StubFollowed("6088.HK", "META")).sweep();

		StubProvider second = new StubProvider();
		second.refuse.add("6088.HK");
		second.refuse.add("SCWX.L");
		Swept swept = sweepWith(second, new StubFollowed("6088.HK", "SCWX.L", "META")).sweep();

		assertThat(swept.failedSymbols()).containsExactlyInAnyOrder("6088.HK", "SCWX.L");
		assertThat(swept.newlyFailed())
				.as("only the symbol that lost coverage since the last sweep")
				.containsExactly("SCWX.L");
	}

	@Test
	@DisplayName("the first sweep reports every refusal as new")
	void firstSweepReportsAllRefusalsAsNew() {
		// Nothing was known before it, so every gap is news exactly once.
		StubProvider provider = new StubProvider();
		provider.refuse.add("6088.HK");

		assertThat(sweepWith(provider, new StubFollowed("6088.HK", "META")).sweep().newlyFailed())
				.containsExactly("6088.HK");
	}

	@Test
	@DisplayName("a symbol that regains coverage stops being reported")
	void recoveredSymbolIsNotReported() {
		// What the four instrument overrides did: the refusal disappears and stays gone.
		StubProvider failing = new StubProvider();
		failing.refuse.add("NOKIA.HE");
		sweepWith(failing, new StubFollowed("NOKIA.HE")).sweep();

		Swept fixed = sweepWith(new StubProvider(), new StubFollowed("NOK")).sweep();

		assertThat(fixed.failedSymbols()).isEmpty();
		assertThat(fixed.newlyFailed()).isEmpty();
	}

	@Test
	@DisplayName("an instrument that never reports is not swept and not counted as refused")
	void nonReporterLeavesTheSweepEntirely() {
		// SCWX.L is an ETF: no symbol would fix it, and leaving it in the refused list makes that
		// list permanent noise rather than a list of things somebody can act on.
		StubProvider provider = new StubProvider();
		provider.answers.put("AAPL", List.of(entry("AAPL", LocalDate.of(2026, 10, 28), "2.0", null)));

		Swept swept = new EarningsCalendarSweepService(provider, new NonReporter(), calendar,
				history, settings(), InstrumentSettings.of(), CLOCK).sweep();

		assertThat(provider.asked).containsExactly("AAPL");
		assertThat(swept.failedSymbols())
				.as("a fund is not a coverage gap")
				.isEmpty();
		assertThat(swept.neverReport())
				.as("but it is named, so its absence reads as a decision")
				.containsExactly("SCWX.L");
	}

	@Test
	@DisplayName("the near refresh skips an instrument flagged after its rows were stored")
	void nearRefreshHonoursTheExclusion() {
		// The full sweep retires only a flagged instrument's FUTURE rows and keeps its past, so a
		// row inside the settle-back window would otherwise be re-fetched before every digest pass
		// for ever — spending requests on a name the design has decided to stop asking about.
		calendar.upsert(List.of(new Entry("SCWX.L", "LU1", "A Fund", TODAY,
				new BigDecimal("1.0"), null, Instant.parse("2026-08-18T06:00:00Z"))));

		StubProvider provider = new StubProvider();
		new EarningsCalendarSweepService(provider, new StubFollowed(), calendar, history, settings(),
				InstrumentSettings.of(new AgentProperties.InstrumentProperties("LU1", null, null,
						null, null, null, null, false)),
				CLOCK).refreshNear();

		assertThat(provider.asked)
				.as("a flagged instrument is not re-asked, whatever rows survive for it")
				.isEmpty();
	}
	@Test
	@DisplayName("a symbol that has reported has its quarters asked for once, and merged by period")
	void quartersAskedOncePerReport() {
		StubProvider provider = new StubProvider();
		provider.answers.put("TSM", List.of(entry("TSM", LocalDate.of(2026, 8, 14), "29.2", "148.9")));
		provider.quarters.put("TSM", List.of(
				new FinanceClient.Quarter(LocalDate.of(2026, 6, 30), new BigDecimal("24.5"),
						new BigDecimal("27.25")),
				new FinanceClient.Quarter(LocalDate.of(2026, 3, 31), new BigDecimal("21.1"),
						new BigDecimal("22.07"))));
		StubFollowed followed = new StubFollowed("TSM", "META");

		sweepWith(provider, followed).sweep();
		sweepWith(provider, followed).refreshNear();

		assertThat(provider.askedQuarters)
				.as("META has not reported, and TSM is not asked again for the same report")
				.containsExactly("TSM");
		assertThat(history.read("TSM")).hasValueSatisfying(held -> {
			assertThat(held.isin()).isEqualTo("ISIN-TSM");
			assertThat(held.quarters()).extracting(quarter -> quarter.period())
					.containsExactly(LocalDate.of(2026, 6, 30), LocalDate.of(2026, 3, 31));
		});

		history.merge("TSM", "ISIN-TSM", List.of(new EarningsHistoryRepository.Quarter(
				LocalDate.of(2026, 9, 30), null, new BigDecimal("30"))), Instant.parse("2026-08-19T07:00:00Z"));
		assertThat(history.read("TSM").orElseThrow().quarters()).hasSize(3);
	}

	@Test
	@DisplayName("a report newer than the last ask makes the symbol due again; a refusal is retried")
	void dueAgainAfterANewReport() {
		history.merge("TSM", "ISIN-TSM", List.of(), Instant.parse("2026-05-01T06:00:00Z"));
		StubProvider provider = new StubProvider();
		provider.answers.put("TSM", List.of(entry("TSM", LocalDate.of(2026, 8, 14), "29.2", "148.9")));
		provider.answers.put("CSIQ", List.of(entry("CSIQ", LocalDate.of(2026, 8, 13), "-0.1", "-1.4")));
		provider.refuseQuarters.add("CSIQ");

		Swept swept = sweepWith(provider, new StubFollowed("TSM", "CSIQ")).sweep();
		sweepWith(provider, new StubFollowed("TSM", "CSIQ")).refreshNear();

		assertThat(provider.askedQuarters).containsExactly("TSM", "CSIQ", "CSIQ");
		assertThat(history.read("TSM").orElseThrow().fetchedAt()).isEqualTo(CLOCK.instant());
		assertThat(history.read("CSIQ")).isEmpty();
		assertThat(swept.failedSymbols()).as("the calendar itself answered").isEmpty();
	}

	@Test
	@DisplayName("with no name stored yet the sweep leaves no marker, so the next tick asks again")
	void nothingFollowedIsNotASweep() {
		sweepWith(new StubProvider(), new StubFollowed()).sweep();

		assertThat(calendar.readRefresh()).isEmpty();
	}

	@Test
	@DisplayName("an actual filled from the quarters outlives a refresh whose row still has none")
	void nearRefreshKeepsAFilledActual() {
		LocalDate yesterday = TODAY.minusDays(1);
		storedPassed("AVGO", yesterday, "1.30", "1.41");
		StubProvider provider = new StubProvider();
		provider.answers.put("AVGO", List.of(entry("AVGO", yesterday, "1.30", null)));

		sweepWith(provider, new StubFollowed("AVGO")).refreshNear();

		assertThat(calendar.latestOnOrBefore("ISIN-AVGO", TODAY)).hasValueSatisfying(
				latest -> assertThat(latest.epsActual()).isEqualByComparingTo("1.41"));
	}
}
