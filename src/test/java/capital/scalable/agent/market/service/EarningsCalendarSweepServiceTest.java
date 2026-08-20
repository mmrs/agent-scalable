package capital.scalable.agent.market.service;

import java.math.BigDecimal;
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
import capital.scalable.agent.market.repository.EarningsCalendarDocumentRepository;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Entry;
import capital.scalable.agent.market.repository.EarningsRefreshDocumentRepository;
import capital.scalable.agent.market.repository.MongoEarningsCalendarRepository;
import capital.scalable.agent.market.service.EarningsCalendarSweepService.Swept;

import static org.assertj.core.api.Assertions.assertThat;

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

	private static MongoEarningsCalendarRepository calendar;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		calendar = new MongoEarningsCalendarRepository(
				mongo.repository(EarningsCalendarDocumentRepository.class),
				mongo.repository(EarningsRefreshDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.dropDatabase();
	}

	/** A provider whose answers the test dictates, recording exactly what it was asked. */
	private static final class StubProvider extends FinanceClient {

		private final Map<String, List<FinanceClient.Earnings>> answers = new HashMap<>();

		private final List<String> refuse = new ArrayList<>();

		private final List<String> asked = new ArrayList<>();

		private final List<String> spans = new ArrayList<>();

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
			if (this.refuse.contains(symbol)) {
				throw new MarketDataException("HTTP 403 from /calendar/earnings");
			}
			return this.answers.getOrDefault(symbol, List.of());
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
		return new EarningsProperties(true, List.of(), List.of(), null, Duration.ofMinutes(1),
				BigDecimal.ZERO, true, true,
				new EarningsProperties.CalendarProperties(Duration.ofDays(90),
						Duration.ofDays(1825), Duration.ofDays(7), Duration.ofHours(24),
						Duration.ofHours(1), Duration.ofHours(36)));
	}

	private static EarningsCalendarSweepService sweepWith(StubProvider provider,
			StubFollowed followed) {
		return new EarningsCalendarSweepService(provider, followed, calendar, settings(), InstrumentSettings.of(), CLOCK);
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
		// The provider drops past entries within weeks — AVGO's 03.06.2026 report returns nothing
		// from its calendar today. If absence deleted past rows, the settle-back pass would erase
		// each reporting date days after recording it.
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
				new StubFollowed("AVGO"), calendar, settings(), InstrumentSettings.of(), CLOCK);

		assertThat(sweep.sweep().reason()).contains("no market-data API key");
		assertThat(calendar.readRefresh())
				.as("a sweep that could not run must not claim the calendar was verified")
				.isEmpty();
	}

	@Test
	@DisplayName("a report rescheduled on the day it was due leaves no phantom")
	void rescheduleOnTheDueDayLeavesNoPhantom() {
		// Withdrawal used to be bounded to dates strictly after today, so a move announced on the
		// due date left the old row for ever — and "last reported" answered with it.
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
				settings(), InstrumentSettings.of(), CLOCK).sweep();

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
		new EarningsCalendarSweepService(provider, new StubFollowed(), calendar, settings(),
				InstrumentSettings.of(new AgentProperties.InstrumentProperties("LU1", null, null,
						null, null, null, null, false)),
				CLOCK).refreshNear();

		assertThat(provider.asked)
				.as("a flagged instrument is not re-asked, whatever rows survive for it")
				.isEmpty();
	}
}
