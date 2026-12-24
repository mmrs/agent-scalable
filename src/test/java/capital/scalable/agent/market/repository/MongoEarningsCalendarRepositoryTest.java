package capital.scalable.agent.market.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.market.entity.EarningsCalendarEntity;
import capital.scalable.agent.market.entity.EarningsRefreshEntity;
import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Entry;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Refresh;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The stored calendar against a real database.
 *
 * <p>The pins that matter: a re-fetch replaces rather than duplicating, so a pending entry becomes
 * reported in place, and "when did it last report" is answered by reporting date, never write order.
 *
 * <p>And dropping a rescheduled future date leaves the past alone — the past is the record the
 * provider can no longer re-serve.
 *
 * <p>Retention is not exercised here — it is a TTL index, and Mongo's reaper is not promptly
 * observable. {@code SchemaChangelogTest} asserts the index instead, which is the thing this
 * change actually controls.
 */
@DisplayName("the earnings calendar in MongoDB")
class MongoEarningsCalendarRepositoryTest {

	private static final String DATABASE = "agent_earnings_calendar_test";

	private static final Instant FETCHED = Instant.parse("2026-08-19T06:00:00Z");

	private static final LocalDate TODAY = LocalDate.of(2026, 8, 19);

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
		mongo.emptyDatabase();
	}

	private static Entry entry(String symbol, LocalDate date, String estimate, String actual) {
		return new Entry(symbol, "ISIN-" + symbol, symbol + " Inc", date, new BigDecimal(estimate),
				Objects.isNull(actual) ? null : new BigDecimal(actual), FETCHED);
	}

	@Test
	@DisplayName("a re-fetch replaces the entry rather than storing it twice")
	void reFetchReplaces() {
		// The lifecycle this exists for: stored while pending, revisited once the actual is out.
		calendar.upsert(List.of(entry("AVGO", LocalDate.of(2026, 9, 2), "3.30", null)));
		calendar.upsert(List.of(entry("AVGO", LocalDate.of(2026, 9, 2), "3.30", "3.44")));

		List<Entry> stored = calendar.inRange(TODAY, TODAY.plusDays(90));

		assertThat(stored).hasSize(1);
		assertThat(stored.get(0).reported()).isTrue();
		assertThat(stored.get(0).epsActual()).isEqualByComparingTo("3.44");
	}

	@Test
	@DisplayName("the time of day round-trips, and a revision overwrites it in place")
	void timeOfDayRoundTrips() {
		LocalDate date = LocalDate.of(2026, 9, 2);
		Entry pending = entry("AVGO", date, "3.30", null);
		calendar.upsert(List.of(withTime(pending, ReportTime.BEFORE_OPEN)));
		calendar.upsert(List.of(withTime(pending, ReportTime.AFTER_CLOSE)));

		List<Entry> stored = calendar.inRange(TODAY, TODAY.plusDays(90));

		assertThat(stored).singleElement()
				.extracting(Entry::time).isEqualTo(ReportTime.AFTER_CLOSE);
	}

	@Test
	@DisplayName("the EPS currency round-trips")
	void epsCurrencyRoundTrips() {
		Entry pending = entry("SKHY", LocalDate.of(2026, 10, 27), "84254.5384", null);
		calendar.upsert(List.of(new Entry(pending.symbol(), pending.isin(), pending.name(),
				pending.date(), pending.epsEstimate(), pending.epsActual(), pending.time(), "KRW",
				pending.fetchedAt())));

		assertThat(calendar.inRange(LocalDate.of(2026, 10, 27), LocalDate.of(2026, 10, 27)))
				.singleElement()
				.extracting(Entry::epsCurrency).isEqualTo("KRW");
	}

	@Test
	@DisplayName("a row written before the time of day existed reads as unknown")
	void preChangeRowReadsUnknown() {
		// As the previous code wrote it: the row exists, the reportTime key does not.
		calendar.upsert(List.of(entry("NKE", LocalDate.of(2026, 9, 28), "0.4444", null)));
		mongo.template().getCollection(EarningsCalendarEntity.COLLECTION).updateOne(
				new Document("_id", "NKE|2026-09-28"),
				new Document("$unset", new Document("reportTime", "")));
		assertThat(mongo.template().getCollection(EarningsCalendarEntity.COLLECTION)
				.find(new Document("_id", "NKE|2026-09-28")).first()).doesNotContainKey("reportTime");

		assertThat(calendar.inRange(LocalDate.of(2026, 9, 28), LocalDate.of(2026, 9, 28)))
				.singleElement()
				.satisfies(stored -> {
					assertThat(stored.time()).isEqualTo(ReportTime.UNKNOWN);
					assertThat(stored.epsEstimate()).isEqualByComparingTo("0.4444");
				});
	}

	@Test
	@DisplayName("a sweep record written before held symbols existed does not claim none were held")
	void preChangeRefreshKnowsNoHolding() {
		calendar.writeRefresh(new Refresh(FETCHED, 2, 0, List.of(), List.of("AAPL", "ASML"),
				LocalDate.of(2026, 11, 17), List.of(), List.of("AAPL")));
		mongo.template().getCollection(EarningsRefreshEntity.COLLECTION).updateOne(
				new Document("_id", EarningsRefreshEntity.CURRENT),
				new Document("$unset", new Document("heldSymbols", "")));

		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh -> {
			assertThat(refresh.knowsHeld()).isFalse();
			assertThat(refresh.sweptSymbols()).containsExactly("AAPL", "ASML");
		});
	}

	@Test
	@DisplayName("unreachable symbols round-trip, and a marker without them reads as none")
	void unreachableSymbolsRoundTrip() {
		calendar.writeRefresh(new Refresh(FETCHED, 2, 0, List.of(), List.of("UNH", "ASML"),
				LocalDate.of(2026, 11, 17), List.of(), List.of(), List.of("UNH")));
		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh ->
				assertThat(refresh.unreachableSymbols()).containsExactly("UNH"));

		mongo.template().getCollection(EarningsRefreshEntity.COLLECTION).updateOne(
				new Document("_id", EarningsRefreshEntity.CURRENT),
				new Document("$unset", new Document("unreachableSymbols", "")));
		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh ->
				assertThat(refresh.unreachableSymbols()).isEmpty());
	}

	@Test
	@DisplayName("held symbols round-trip, and an empty list stays empty rather than unknown")
	void heldSymbolsRoundTrip() {
		calendar.writeRefresh(new Refresh(FETCHED, 1, 0, List.of(), List.of("ASML"),
				LocalDate.of(2026, 11, 17), List.of(), List.of()));

		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh -> {
			assertThat(refresh.knowsHeld()).isTrue();
			assertThat(refresh.heldSymbols()).isEmpty();
		});
	}

	private static Entry withTime(Entry entry, ReportTime time) {
		return new Entry(entry.symbol(), entry.isin(), entry.name(), entry.date(),
				entry.epsEstimate(), entry.epsActual(), time, entry.fetchedAt());
	}

	@Test
	@DisplayName("two adjacent dates for one company are both kept")
	void adjacentDatesBothKept() {
		// BYDDY really is carried against 28. and 29.10.2026 with the same estimate. Choosing
		// between them would mean inventing a preference between two provider claims.
		calendar.upsert(List.of(
				entry("BYDDY", LocalDate.of(2026, 10, 28), "1.40", null),
				entry("BYDDY", LocalDate.of(2026, 10, 29), "1.40", null)));

		assertThat(calendar.inRange(TODAY, TODAY.plusDays(90)))
				.extracting(Entry::date)
				.containsExactly(LocalDate.of(2026, 10, 28), LocalDate.of(2026, 10, 29));
	}

	@Test
	@DisplayName("a range read excludes what falls outside it, both ends inclusive")
	void rangeReadExcludesOutside() {
		calendar.upsert(List.of(
				entry("A", LocalDate.of(2026, 8, 18), "1", "1"),
				entry("B", LocalDate.of(2026, 8, 19), "1", null),
				entry("C", LocalDate.of(2026, 8, 25), "1", null),
				entry("D", LocalDate.of(2026, 8, 26), "1", null)));

		assertThat(calendar.inRange(LocalDate.of(2026, 8, 19), LocalDate.of(2026, 8, 25)))
				.extracting(Entry::symbol)
				.containsExactly("B", "C");
	}

	@Test
	@DisplayName("the last report is the latest date, not the most recently written row")
	void lastReportIsByDateNotWriteOrder() {
		// Written newest-first on purpose: an implementation sorting by insertion would pass a
		// naive test and then name a report that had already been superseded.
		calendar.upsert(List.of(entry("AVGO", LocalDate.of(2026, 3, 5), "2.0", "2.1")));
		calendar.upsert(List.of(entry("AVGO", LocalDate.of(2026, 6, 3), "2.4", "2.44")));
		calendar.upsert(List.of(entry("AVGO", LocalDate.of(2025, 12, 11), "1.9", "1.95")));

		assertThat(calendar.latestOnOrBefore("ISIN-AVGO", TODAY))
				.hasValueSatisfying(latest -> {
					assertThat(latest.date()).isEqualTo(LocalDate.of(2026, 6, 3));
					assertThat(latest.epsActual()).isEqualByComparingTo("2.44");
				});
	}

	@Test
	@DisplayName("a future date is not offered as the last report")
	void futureDateIsNotTheLastReport() {
		calendar.upsert(List.of(
				entry("AVGO", LocalDate.of(2026, 6, 3), "2.4", "2.44"),
				entry("AVGO", LocalDate.of(2026, 9, 2), "3.3", null)));

		assertThat(calendar.latestOnOrBefore("ISIN-AVGO", TODAY))
				.hasValueSatisfying(latest ->
						assertThat(latest.date()).isEqualTo(LocalDate.of(2026, 6, 3)));
	}

	@Test
	@DisplayName("a symbol with nothing behind today has no last report")
	void noPastEntryMeansNoLastReport() {
		calendar.upsert(List.of(entry("META", LocalDate.of(2026, 10, 27), "6.9", null)));

		assertThat(calendar.latestOnOrBefore("ISIN-META", TODAY)).isEmpty();
	}

	@Test
	@DisplayName("the earliest date held says how far the record reaches")
	void earliestDateHeld() {
		assertThat(calendar.earliestDateHeld()).isEmpty();

		calendar.upsert(List.of(
				entry("A", LocalDate.of(2026, 6, 3), "1", "1"),
				entry("B", LocalDate.of(2025, 11, 20), "1", "1")));

		assertThat(calendar.earliestDateHeld()).hasValue(LocalDate.of(2025, 11, 20));
	}

	@Test
	@DisplayName("symbols dated in a window come back once each")
	void symbolsDatedInAreDistinct() {
		// What the near refresh asks for: the handful of names with a date in the settle-back
		// window, not the ninety it would otherwise re-request before every digest pass.
		calendar.upsert(List.of(
				entry("XIACY", LocalDate.of(2026, 8, 18), "0.23", null),
				entry("XIACY", LocalDate.of(2026, 8, 19), "0.23", null),
				entry("BIDU", LocalDate.of(2026, 8, 18), "1.9", "2.0"),
				entry("META", LocalDate.of(2026, 10, 27), "6.9", null)));

		assertThat(calendar.symbolsDatedIn(TODAY.minusDays(7), TODAY))
				.containsExactlyInAnyOrder("XIACY", "BIDU");
	}

	@Test
	@DisplayName("a rescheduled future date is dropped and the past is left alone")
	void futureIsReplacedAndPastSurvives() {
		// The asymmetry the whole sync rests on. Ahead of today the provider is authoritative;
		// behind it, its silence means only that it has forgotten, and forgetting is precisely
		// what the retained record exists to survive.
		calendar.upsert(List.of(
				entry("AVGO", LocalDate.of(2026, 6, 3), "2.4", "2.44"),
				entry("AVGO", LocalDate.of(2026, 9, 2), "3.3", null),
				entry("AVGO", LocalDate.of(2026, 9, 9), "3.3", null)));

		calendar.removeUnconfirmedFrom("AVGO", TODAY, List.of(LocalDate.of(2026, 9, 9)));

		assertThat(calendar.inRange(LocalDate.of(2020, 1, 1), TODAY.plusDays(365)))
				.extracting(Entry::date)
				.containsExactly(LocalDate.of(2026, 6, 3), LocalDate.of(2026, 9, 9));
	}

	@Test
	@DisplayName("a cancelled report clears the future without touching the record")
	void cancelledReportClearsFutureOnly() {
		calendar.upsert(List.of(
				entry("AVGO", LocalDate.of(2026, 6, 3), "2.4", "2.44"),
				entry("AVGO", LocalDate.of(2026, 9, 2), "3.3", null)));

		calendar.removeUnconfirmedFrom("AVGO", TODAY, List.of());

		assertThat(calendar.inRange(LocalDate.of(2020, 1, 1), TODAY.plusDays(365)))
				.extracting(Entry::date)
				.containsExactly(LocalDate.of(2026, 6, 3));
	}

	@Test
	@DisplayName("one symbol's replacement leaves other symbols untouched")
	void replacementIsPerSymbol() {
		// A symbol whose fetch failed must lose nothing, which only holds if removal is scoped.
		calendar.upsert(List.of(
				entry("AVGO", LocalDate.of(2026, 9, 2), "3.3", null),
				entry("META", LocalDate.of(2026, 10, 27), "6.9", null)));

		calendar.removeUnconfirmedFrom("AVGO", TODAY, List.of());

		assertThat(calendar.inRange(TODAY, TODAY.plusDays(365)))
				.extracting(Entry::symbol)
				.containsExactly("META");
	}

	@Test
	@DisplayName("no refresh recorded reads as cold, not as an empty calendar")
	void noRefreshReadsCold() {
		assertThat(calendar.readRefresh()).isEmpty();
	}

	@Test
	@DisplayName("the refresh marker round-trips, failures named rather than only counted")
	void refreshMarkerRoundTrips() {
		calendar.writeRefresh(new Refresh(FETCHED, 87, 6,
				List.of("6088.HK", "G24.DE", "DHER.DE", "NOKIA.HE", "SCWX.L", "ADYEN.AS"),
				List.of("AVGO", "6088.HK"), LocalDate.of(2026, 11, 17), List.of()));

		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh -> {
			assertThat(refresh.completedAt()).isEqualTo(FETCHED);
			assertThat(refresh.symbolsSwept()).isEqualTo(87);
			assertThat(refresh.symbolsFailed()).isEqualTo(6);
			assertThat(refresh.failedSymbols()).contains("6088.HK", "ADYEN.AS");
		});
	}

	@Test
	@DisplayName("a later sweep replaces the marker rather than accumulating markers")
	void refreshMarkerIsReplaced() {
		calendar.writeRefresh(new Refresh(FETCHED, 87, 6, List.of("6088.HK"), List.of("AVGO"), LocalDate.of(2026, 11, 17), List.of()));
		calendar.writeRefresh(new Refresh(FETCHED.plusSeconds(86400), 87, 0, List.of(), List.of("AVGO"), LocalDate.of(2026, 11, 17), List.of()));

		assertThat(mongo.template().getCollection("earnings_refresh").countDocuments())
				.isEqualTo(1);
		assertThat(calendar.readRefresh()).hasValueSatisfying(refresh ->
				assertThat(refresh.symbolsFailed()).isZero());
	}

	@Test
	@DisplayName("a date that has arrived is withdrawn when the provider moved the report away")
	void arrivedButUnconfirmedDateIsWithdrawn() {
		// The phantom this exists to stop: a report rescheduled on the day it was due. Bounded to
		// dates strictly after today, the stale row survives and answers "last reported" for years
		// about a day on which nothing happened.
		calendar.upsert(List.of(
				entry("AVGO", TODAY, "3.3", null),
				entry("AVGO", LocalDate.of(2026, 9, 16), "3.3", null)));

		calendar.removeUnconfirmedFrom("AVGO", TODAY, List.of(LocalDate.of(2026, 9, 16)));

		assertThat(calendar.inRange(LocalDate.of(2020, 1, 1), TODAY.plusDays(365)))
				.extracting(Entry::date)
				.containsExactly(LocalDate.of(2026, 9, 16));
	}

	@Test
	@DisplayName("a published actual is never withdrawn, whatever the provider stops saying")
	void confirmedReportIsNeverWithdrawn() {
		// A figure is proof the report happened. No later silence may retract it, or the record
		// would lose exactly the reports it exists to remember.
		calendar.upsert(List.of(
				entry("AVGO", TODAY, "3.3", "3.44"),
				entry("AVGO", TODAY.plusDays(2), "3.3", null)));

		calendar.removeUnconfirmedFrom("AVGO", TODAY, List.of());

		assertThat(calendar.inRange(LocalDate.of(2020, 1, 1), TODAY.plusDays(365)))
				.extracting(Entry::date)
				.containsExactly(TODAY);
	}

	@Test
	@DisplayName("an unfollowed name loses its future dates and keeps its past")
	void unfollowedFuturesAreRetired() {
		// A sold holding is never swept again, so nothing else would ever retire its forward
		// dates — and the tool would keep answering them as a followed instrument.
		calendar.upsert(List.of(
				entry("CRM", LocalDate.of(2026, 6, 3), "2.0", "2.1"),
				entry("CRM", LocalDate.of(2026, 8, 26), "3.3", null),
				entry("NVDA", LocalDate.of(2026, 8, 26), "2.1", null)));

		calendar.removeUnfollowedFutures(TODAY, List.of("NVDA"), List.of());

		assertThat(calendar.inRange(LocalDate.of(2020, 1, 1), TODAY.plusDays(365)))
				.extracting(Entry::symbol, Entry::date)
				.containsExactlyInAnyOrder(
						org.assertj.core.api.Assertions.tuple("CRM", LocalDate.of(2026, 6, 3)),
						org.assertj.core.api.Assertions.tuple("NVDA", LocalDate.of(2026, 8, 26)));
	}

	@Test
	@DisplayName("an empty followed set retires nothing rather than everything")
	void emptyFollowedSetRetiresNothing() {
		// A sweep never reports nothing followed. Reading it that way would delete the entire
		// forward calendar on the strength of one bad snapshot.
		calendar.upsert(List.of(entry("NVDA", LocalDate.of(2026, 8, 26), "2.1", null)));

		calendar.removeUnfollowedFutures(TODAY, List.of(), List.of());

		assertThat(calendar.inRange(TODAY, TODAY.plusDays(365))).hasSize(1);
	}

	@Test
	@DisplayName("a corrected symbol keeps the history the instrument accumulated under the old one")
	void historyFollowsTheInstrumentNotTheSymbol() {
		// Market-data symbols are corrected from time to time — NOKIA.HE to NOK, for one.
		//
		// Keyed on the symbol, every date under the old one becomes unreachable while its rows sit
		// in the collection, and the tool answers "no reporting date is held" for a name it holds.
		calendar.upsert(List.of(
				new Entry("NOKIA.HE", "FI0009000681", "Nokia", LocalDate.of(2026, 4, 24),
						new BigDecimal("0.09"), new BigDecimal("0.10"), FETCHED),
				new Entry("NOK", "FI0009000681", "Nokia", LocalDate.of(2026, 7, 23),
						new BigDecimal("0.10"), new BigDecimal("0.11"), FETCHED)));

		assertThat(calendar.isinForSymbol("NOK")).hasValue("FI0009000681");
		assertThat(calendar.latestOnOrBefore("FI0009000681", TODAY))
				.hasValueSatisfying(latest ->
						assertThat(latest.date()).isEqualTo(LocalDate.of(2026, 7, 23)));
		assertThat(calendar.latestOnOrBefore("FI0009000681", LocalDate.of(2026, 6, 1)))
				.as("the pre-rename date is still reachable through the instrument")
				.hasValueSatisfying(latest -> {
					assertThat(latest.date()).isEqualTo(LocalDate.of(2026, 4, 24));
					assertThat(latest.symbol()).isEqualTo("NOKIA.HE");
				});
	}

	@Test
	@DisplayName("an unknown symbol resolves to no instrument")
	void unknownSymbolResolvesToNothing() {
		assertThat(calendar.isinForSymbol("NOPE")).isEmpty();
	}

	/**
	 * The boundary the derived query turns on.
	 *
	 * <p>Written as a strictly-after query, this excluded a report dated today — so a reminder led
	 * by zero days, owed at a time on the reporting date itself, became unresolvable the moment
	 * that date arrived and was never delivered. Once a quarter, in silence.
	 *
	 * <p>The services that use it were tested against a stubbed port, so only a test against the
	 * real query could see it.
	 */
	@Test
	@DisplayName("the soonest report includes one dated on the day asked about")
	void earliestAfterIncludesTheDayItself() {
		LocalDate today = LocalDate.of(2026, 11, 30);
		calendar.upsert(List.of(
				entry("OKTA", today, "0.95", null),
				entry("OKTA", LocalDate.of(2027, 3, 2), "1.05", null)));

		assertThat(calendar.earliestAfter("ISIN-OKTA", today))
				.as("a zero-day lead is owed on the reporting date, so that date must resolve")
				.hasValueSatisfying(found -> assertThat(found.date()).isEqualTo(today));

		assertThat(calendar.earliestAfter("ISIN-OKTA", today.plusDays(1)))
				.as("once the day has passed, the next one is the answer")
				.hasValueSatisfying(found ->
						assertThat(found.date()).isEqualTo(LocalDate.of(2027, 3, 2)));
	}

	@Test
	@DisplayName("an instrument kept by its ISIN keeps its future dates under any symbol")
	void keptIsinsKeepTheirFutures() {
		calendar.upsert(List.of(
				new Entry("OLD", "KEPT", "Kept", TODAY.plusDays(5), null, null, Instant.EPOCH),
				new Entry("GONE", "LEFT", "Left", TODAY.plusDays(5), null, null, Instant.EPOCH)));

		calendar.removeUnfollowedFutures(TODAY, List.of("NVDA"), List.of("KEPT"));

		assertThat(calendar.inRange(TODAY, TODAY.plusDays(9))).extracting(Entry::symbol).containsExactly("OLD");
	}
}
