package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.TestGates;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.portfolio.model.ObservedRange;
import capital.scalable.agent.portfolio.model.PriceAnomaly;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.portfolio.model.WindowChange;
import capital.scalable.agent.portfolio.repository.MongoPriceHistoryRepository;
import capital.scalable.agent.portfolio.repository.PriceHistoryDocumentRepository;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import capital.scalable.agent.schedule.service.MarketHoursService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A window is answered from stored bars or not at all — and never across a suspected split.
 *
 * <p>The two ways of having no figure must stay distinguishable. "Not running long enough" fixes
 * itself; "a split sits inside this window" is a refusal, because prices either side of one are on
 * different scales and the arithmetic would look ordinary while being wrong by the split ratio.
 *
 * <p>Driven through {@code viewFor}, which is the only path a report takes. Testing a
 * per-instrument variant instead would validate code the brief never runs, and a divergence
 * between the two would leave every assertion here green while the report went wrong.
 */
@DisplayName("windows are answered from history, or declined with a reason")
class PriceWindowServiceTest {

	private static final String DATABASE = "agent_price_window_test";

	private static final String ISIN = "US0378331005";

	private static final LocalDate TODAY = LocalDate.of(2026, 8, 19);

	private static final BigDecimal PRICE = new BigDecimal("110");

	private static MongoTestSupport.Handle mongo;

	private static PriceHistoryRepository history;

	private static PriceWindowService windows;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		history = new MongoPriceHistoryRepository(
				mongo.repository(PriceHistoryDocumentRepository.class), mongo.template());
		windows = new PriceWindowService(history, marketHours(),
				new PriceProperties(new BigDecimal("35"), new BigDecimal("0.03"),
						List.of(1, 7, 30, 365), 2, Duration.ZERO, "6m", 2, new BigDecimal("90"), Duration.ofDays(30)));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	private static MarketHoursService marketHours() {
		return new MarketHoursService(new AgentProperties(
				new VerdictProperties(new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
						TestGates.realert("0.7", "0.5", "1.5", "3.0")),
				new AgentProperties.MonitorProperties(Duration.ofMinutes(15)), AgentProperties.IngestProperties.every("0 * * * * *"),
				new AgentProperties.MarketHoursProperties("Europe/Berlin", LocalTime.of(7, 30),
						LocalTime.of(23, 0),
						List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
								DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)),
				null,
				new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")),
						List.of(new BigDecimal("3")), TestGates.RETRACE),
				new AgentProperties.ReportProperties("output",
						2, 25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90))));
	}

	@BeforeEach
	void clear() {
		mongo.template().getDb().getCollection("price_history").drop();
	}

	/** Straight to the store, bypassing the session gate — this is about reading, not capture. */
	private static void store(LocalDate day, String close) {
		history.capture(
				List.of(new PriceHistoryRepository.Observation(ISIN, new BigDecimal(close), "EUR")),
				day, Instant.parse("2026-08-19T12:00:00Z"));
	}

	private static void storeSplit(LocalDate day, String close) {
		history.capture(List.of(new PriceHistoryRepository.Observation(ISIN,
				new BigDecimal(close), "EUR", PriceAnomaly.SUSPECTED_SPLIT, new BigDecimal("0.1"))),
				day, Instant.parse("2026-08-19T12:00:00Z"));
	}

	/** A chart backfill: a close and nothing else, which is all the broker's chart returns. */
	private static void seed(LocalDate day, String close) {
		history.seed(ISIN, Map.of(day, new BigDecimal(close)), "EUR",
				Instant.parse("2026-08-19T12:00:00Z"), "1y");
	}

	private static void storeShock(LocalDate day, String close) {
		history.capture(List.of(new PriceHistoryRepository.Observation(ISIN,
				new BigDecimal(close), "EUR", PriceAnomaly.PRICE_SHOCK, new BigDecimal("0.6"))),
				day, Instant.parse("2026-08-19T12:00:00Z"));
	}

	private static PriceWindow day() {
		return PriceWindow.ofDays(1);
	}

	private static PriceWindow week() {
		return PriceWindow.ofDays(7);
	}

	private static PriceWindow month() {
		return PriceWindow.ofDays(30);
	}

	private static PriceWindow year() {
		return PriceWindow.ofDays(365);
	}

	/** Every answer for the one instrument, read the way a report reads it. */
	private static List<WindowChange> changes() {
		return windows.viewFor(Map.of(ISIN, PRICE), TODAY).changesFor(ISIN);
	}

	/** Every window's range for the one instrument, keyed as the report looks them up. */
	private static Map<String, ObservedRange> ranges() {
		return windows.viewFor(Map.of(ISIN, PRICE), TODAY).extremesFor(ISIN);
	}

	private WindowChange change(PriceWindow window) {
		return changes().stream()
				.filter(found -> found.window().key().equals(window.key()))
				.findFirst()
				.orElseThrow(() -> new AssertionError("no such window: " + window.key()));
	}

	@Test
	@DisplayName("a store with nothing in it declines every window, giving the reason")
	void anEmptyStoreAnswersNothing() {
		assertThat(changes())
				.hasSize(4 + 1)
				.allSatisfy(change -> {
					assertThat(change.available()).isFalse();
					assertThat(change.unavailable())
							.isEqualTo(WindowChange.Unavailable.NO_BASELINE);
					assertThat(change.reason()).isEqualTo("no history that far back yet");
					assertThat(change.percent()).isNull();
				});
	}

	@Test
	@DisplayName("windows arrive as history reaches back far enough, and not before")
	void windowsBecomeAvailableInOrder() {
		store(TODAY.minusDays(1), "100");

		assertThat(change(day()).available()).isTrue();
		assertThat(change(week()).available()).isFalse();
		assertThat(change(month()).available()).isFalse();
		assertThat(change(year()).available()).isFalse();

		store(TODAY.minusWeeks(1), "100");
		assertThat(change(week()).available()).isTrue();
		assertThat(change(month()).available()).isFalse();

		store(TODAY.minusMonths(1), "100");
		assertThat(change(month()).available()).isTrue();
		assertThat(change(year()).available()).isFalse();

		store(TODAY.minusYears(1), "100");
		assertThat(change(year()).available()).isTrue();
	}

	@Test
	@DisplayName("the change is measured against the stored close")
	void theFigureIsMeasuredAgainstTheStoredClose() {
		store(TODAY.minusDays(1), "100");

		WindowChange day = change(day());
		assertThat(day.percent()).isEqualByComparingTo("10");
		assertThat(day.baselinePrice()).isEqualByComparingTo("100");
		assertThat(day.baselineOn()).isEqualTo(TODAY.minusDays(1));
	}

	@Test
	@DisplayName("the day the baseline actually came from is reported, not the day asked for")
	void theBaselineDateIsStated() {
		// Nothing on the anniversary itself; the nearest earlier row is four days before it.
		store(TODAY.minusYears(1).minusDays(4), "100");

		WindowChange year = change(year());
		assertThat(year.available()).isTrue();
		assertThat(year.baselineOn())
				.as("a figure measured from a different day must say which day")
				.isEqualTo(TODAY.minusYears(1).minusDays(4));
	}

	@Test
	@DisplayName("a baseline later than the target does not count as one")
	void aTooRecentBaselineIsNotABaseline() {
		// Plenty of history, but none of it a year old.
		store(TODAY.minusDays(1), "100");
		store(TODAY.minusMonths(2), "90");

		assertThat(change(year()).available())
				.as("reaching forward to the earliest row would present a two-month move as a year")
				.isFalse();
		assertThat(change(year()).unavailable())
				.isEqualTo(WindowChange.Unavailable.NO_BASELINE);
	}

	@Test
	@DisplayName("year to date measures from the last close of the previous year")
	void yearToDateMeasuresFromNewYearsEve() {
		store(LocalDate.of(2025, 12, 31), "100");

		WindowChange ytd = change(PriceWindow.YEAR_TO_DATE);
		assertThat(ytd.available()).isTrue();
		assertThat(ytd.baselineOn()).isEqualTo(LocalDate.of(2025, 12, 31));
	}

	@Test
	@DisplayName("a suspected split withholds every window that spans it, and only those")
	void aSplitSuppressesSpanningWindowsOnly() {
		store(TODAY.minusYears(1), "1000");
		store(TODAY.minusMonths(1), "1000");
		storeSplit(TODAY.minusDays(10), "100");
		store(TODAY.minusWeeks(1), "100");
		store(TODAY.minusDays(1), "100");

		assertThat(change(year()).unavailable())
				.isEqualTo(WindowChange.Unavailable.SUSPECTED_SPLIT);
		assertThat(change(month()).unavailable())
				.isEqualTo(WindowChange.Unavailable.SUSPECTED_SPLIT);
		assertThat(change(month()).reason())
				.isEqualTo("suspected split in this window");

		assertThat(change(week()).available())
				.as("a window lying entirely after the split is sound")
				.isTrue();
		assertThat(change(day()).available()).isTrue();
	}

	@Test
	@DisplayName("suppression and absent history do not read alike")
	void suppressionIsDistinctFromMissingHistory() {
		storeSplit(TODAY.minusDays(3), "100");
		store(TODAY.minusMonths(1), "1000");

		assertThat(change(month()).unavailable())
				.isEqualTo(WindowChange.Unavailable.SUSPECTED_SPLIT);
		assertThat(change(year()).unavailable())
				.isEqualTo(WindowChange.Unavailable.NO_BASELINE);
		assertThat(change(month()).reason())
				.isNotEqualTo(change(year()).reason());
	}

	@Test
	@DisplayName("a split recorded on the baseline day itself does not suppress")
	void aSplitOnTheBaselineDayIsAlreadyReflected() {
		// The bar's own close is already post-split, so measuring from it crosses nothing.
		storeSplit(TODAY.minusDays(1), "100");

		assertThat(change(day()).available()).isTrue();
		assertThat(change(day()).percent()).isEqualByComparingTo("10");
	}

	@Test
	@DisplayName("a price shock suppresses nothing — the series is sound")
	void aShockLeavesEveryWindowIntact() {
		store(TODAY.minusYears(1), "100");
		store(TODAY.minusMonths(1), "100");
		storeShock(TODAY.minusDays(10), "60");
		store(TODAY.minusDays(1), "100");

		assertThat(changes()).allSatisfy(
				change -> assertThat(change.unavailable())
						.isNotEqualTo(WindowChange.Unavailable.SUSPECTED_SPLIT));
		assertThat(change(year()).available()).isTrue();
	}

	@Test
	@DisplayName("the trailing year's observed extremes come from the stored bars")
	void trailingYearExtremes() {
		store(TODAY.minusYears(1).minusDays(2), "5");   // backs the window, but starts before it
		store(TODAY.minusMonths(6), "80");
		store(TODAY.minusMonths(3), "150");
		store(TODAY.minusDays(1), "100");

		assertThat(windows.viewFor(Map.of(ISIN, PRICE), TODAY).extremesFor(ISIN)
				.get(year().extremesKey())).satisfies(extremes -> {
			assertThat(extremes.available()).isTrue();
			assertThat(extremes.high()).isEqualByComparingTo("150");
			assertThat(extremes.highOn()).isEqualTo(TODAY.minusMonths(3));
			assertThat(extremes.low())
					.as("the baseline day is before the window opens — it must not set the low")
					.isEqualByComparingTo("80");
			assertThat(extremes.lowOn()).isEqualTo(TODAY.minusMonths(6));
		});
	}

	@Test
	@DisplayName("a window longer than the stored history offers no range at all")
	void tooLittleHistoryDeclinesTheRange() {
		// What the live brief did for the two days after capture began: every column, out to
		// "365d range", showed the span of those two days as though it were the year's.
		store(TODAY.minusDays(1), "100");
		store(TODAY, "104");

		Map<String, ObservedRange> ranges =
				windows.viewFor(Map.of(ISIN, PRICE), TODAY).extremesFor(ISIN);

		assertThat(ranges.get(day().extremesKey()).available())
				.as("one day of history does back a one-day range")
				.isTrue();
		assertThat(List.of(week(), month(), year()))
				.as("two days of bars are not a week, a month or a year")
				.allSatisfy(window -> assertThat(ranges.get(window.extremesKey()).unavailable())
						.isEqualTo(ObservedRange.Unavailable.NOT_ENOUGH_HISTORY));
	}

	@Test
	@DisplayName("a split inside the window withholds the range, and says which reason it is")
	void aSplitWithholdsTheRange() {
		// The high would come from before the split and the low from after it, so the span would
		// be wrong by the ratio while reading as an ordinary quiet month.
		store(TODAY.minusDays(40), "900");
		storeSplit(TODAY.minusDays(20), "100");
		store(TODAY.minusDays(1), "104");

		ObservedRange month =
				windows.viewFor(Map.of(ISIN, PRICE), TODAY).extremesFor(ISIN)
						.get(month().extremesKey());

		assertThat(month.available()).isFalse();
		assertThat(month.unavailable())
				.as("history reaches back far enough — this is a refusal, not a wait")
				.isEqualTo(ObservedRange.Unavailable.SUSPECTED_SPLIT);
		assertThat(month.reason()).isEqualTo("suspected split in this window");
		assertThat(month.high()).isNull();
		assertThat(month.low()).isNull();
	}

	@Test
	@DisplayName("the range's two refusals never read alike")
	void theTwoRefusalsAreDistinguishable() {
		store(TODAY.minusDays(40), "900");
		storeSplit(TODAY.minusDays(20), "100");

		Map<String, ObservedRange> ranges =
				windows.viewFor(Map.of(ISIN, PRICE), TODAY).extremesFor(ISIN);

		assertThat(ranges.get(month().extremesKey()).reason())
				.isNotEqualTo(ranges.get(year().extremesKey()).reason());
	}

	@Test
	@DisplayName("observed history backs the change and the range alike")
	void theRangeAndTheChangeAgreeOnWhatIsBacked() {
		store(TODAY.minusDays(40), "90");
		store(TODAY.minusDays(1), "100");

		Map<String, ObservedRange> ranges = ranges();

		assertThat(change(month()).available()).isTrue();
		assertThat(ranges.get(month().extremesKey()).available()).isTrue();
		assertThat(change(year()).unavailable())
				.isEqualTo(WindowChange.Unavailable.NO_BASELINE);
		assertThat(ranges.get(year().extremesKey()).unavailable())
				.isEqualTo(ObservedRange.Unavailable.NOT_ENOUGH_HISTORY);
	}

	@Test
	@DisplayName("a seeded close backs the change but never the range")
	void seededHistoryDoesNotBackARange() {
		// The live shape after a backfill: a year of chart closes, and capture running for days.
		// A seeded row holds no high and no low, so it can only ever back the change — counting
		// it as coverage rendered three captured days under a "365d range" label.
		seed(TODAY.minusYears(1), "90");
		seed(TODAY.minusMonths(6), "95");
		store(TODAY.minusDays(2), "100");
		store(TODAY.minusDays(1), "104");

		assertThat(change(year()).available())
				.as("a seeded close is a sound baseline to measure a change from")
				.isTrue();
		assertThat(ranges().get(year().extremesKey()).unavailable())
				.as("two captured days are not the year's observed high and low")
				.isEqualTo(ObservedRange.Unavailable.NOT_ENOUGH_HISTORY);
	}

	@Test
	@DisplayName("the first day of capture already backs that day's own range")
	void theFirstCapturedDayBacksTheDayRange() {
		// The 1d window spans today alone, and today's bar holds a real observed high and low.
		// Demanding a bar from yesterday asks for a day the range never covers.
		store(TODAY, "104");

		assertThat(ranges().get(day().extremesKey()))
				.satisfies(range -> {
					assertThat(range.available()).isTrue();
					assertThat(range.high()).isEqualByComparingTo("104");
					assertThat(range.low()).isEqualByComparingTo("104");
				});
		assertThat(ranges().get(week().extremesKey()).unavailable())
				.as("one day is still not a week")
				.isEqualTo(ObservedRange.Unavailable.NOT_ENOUGH_HISTORY);
	}

	@Test
	@DisplayName("nothing recorded inside a window does not read as too little history")
	void anEmptyWindowIsNotAShortHistory() {
		// A year of capture behind it, and no bar today — a weekend, or a brief run before the
		// first cycle. Claiming a shortage of history here names a wait that would never end.
		store(TODAY.minusYears(1), "90");
		store(TODAY.minusDays(3), "100");

		assertThat(ranges().get(day().extremesKey()).unavailable())
				.isEqualTo(ObservedRange.Unavailable.NOTHING_RECORDED);
		assertThat(ranges().get(day().extremesKey()).reason())
				.isEqualTo("no prices recorded in this window");
		assertThat(ranges().get(year().extremesKey()).available())
				.as("the year itself is well covered")
				.isTrue();
	}

	/** A view built for an instrument the broker could not price at all. */
	private static WindowChange unpricedChange() {
		return windows.viewFor(java.util.Collections.singletonMap(ISIN, null), TODAY)
				.changesFor(ISIN).get(0);
	}

	@Test
	@DisplayName("an unpriced instrument says so, rather than blaming missing history")
	void anUnpricedInstrumentIsDeclined() {
		store(TODAY.minusDays(1), "100");

		WindowChange unpriced = unpricedChange();
		assertThat(unpriced.available()).isFalse();
		assertThat(unpriced.unavailable())
				.as("a year of history is stored — waiting will not supply a missing quote")
				.isEqualTo(WindowChange.Unavailable.NOT_PRICED);
		assertThat(windows.viewFor(Map.of(ISIN, BigDecimal.ZERO), TODAY).changesFor(ISIN))
				.allSatisfy(change -> assertThat(change.unavailable())
						.isEqualTo(WindowChange.Unavailable.NOT_PRICED));
	}

	@Test
	@DisplayName("a day-change close is offered only when the baseline really is the day before")
	void previousCloseIsOnlyThePrecedingTradingDay() {
		// TODAY is a Wednesday; the preceding trading day is Tuesday.
		store(TODAY.minusDays(1), "100");

		assertThat(windows.viewFor(Map.of(ISIN, PRICE), TODAY).previousCloses())
				.containsEntry(ISIN, new BigDecimal("100"));
	}

	@Test
	@DisplayName("a gap in capture withholds the day-change close rather than ageing it")
	void aStaleBaselineIsNotADayChange() {
		// Nothing on the Tuesday — the agent was down. The newest row is three days old.
		store(TODAY.minusDays(3), "100");

		assertThat(windows.viewFor(Map.of(ISIN, PRICE), TODAY).previousCloses())
				.as("a three-day move must not be published as one day's")
				.doesNotContainKey(ISIN);
		assertThat(change(day()).available())
				.as("the DAY column still answers — it names the day it measured from")
				.isTrue();
		assertThat(change(day()).baselineOn()).isEqualTo(TODAY.minusDays(3));
	}

	@Test
	@DisplayName("a split between the baseline and today withholds the day-change close too")
	void aSplitWithholdsThePreviousClose() {
		store(TODAY.minusDays(1), "1000");
		storeSplit(TODAY, "100");

		assertThat(windows.viewFor(Map.of(ISIN, PRICE), TODAY).previousCloses())
				.doesNotContainKey(ISIN);
	}

	@Test
	@DisplayName("one view answers every window for every instrument")
	void theViewCoversThePortfolio() {
		store(TODAY.minusDays(1), "100");
		history.capture(List.of(new PriceHistoryRepository.Observation(
				"NL0010273215", new BigDecimal("50"), "EUR")),
				TODAY.minusDays(1), Instant.parse("2026-08-19T12:00:00Z"));

		var view = windows.viewFor(
				Map.of(ISIN, PRICE, "NL0010273215", new BigDecimal("55")), TODAY);

		assertThat(view.changesFor(ISIN)).hasSize(4 + 1);
		assertThat(view.changesFor("NL0010273215")).hasSize(4 + 1);
		assertThat(view.previousCloses()).containsKeys(ISIN, "NL0010273215");
		assertThat(view.changesFor("UNKNOWN")).isEmpty();
	}

	@Test
	@DisplayName("before the day's first price, the day change is the last session's move and not zero")
	void beforeTheFirstPriceTheLastSessionCounts() {
		store(TODAY.minusDays(2), "100");
		store(TODAY.minusDays(1), PRICE.toPlainString());

		assertThat(windows.viewFor(Map.of(ISIN, PRICE), TODAY).previousCloses())
				.containsEntry(ISIN, new BigDecimal("100"));
	}

	@Test
	@DisplayName("a last session that closed flat stays flat on the weekend, and once today has a price")
	void aFlatSessionStaysFlat() {
		LocalDate saturday = TODAY.plusDays(3);
		store(saturday.minusDays(3), "100");
		store(saturday.minusDays(2), PRICE.toPlainString());
		store(saturday.minusDays(1), PRICE.toPlainString());

		assertThat(windows.viewFor(Map.of(ISIN, PRICE), saturday).previousCloses())
				.containsEntry(ISIN, PRICE);
	}

	@Test
	@DisplayName("on a weekend, and before the day's first price, one day's change is the last session's")
	void oneDayIsTheLastSession() {
		LocalDate friday = TODAY.plusDays(2);
		store(friday.minusDays(1), "100");
		store(friday, PRICE.toPlainString());

		for (LocalDate day : List.of(friday, friday.plusDays(1), friday.plusDays(3))) {
			assertThat(windows.viewFor(Map.of(ISIN, PRICE), day).changesFor(ISIN).get(0).baselineOn())
					.as("asked on %s", day).isEqualTo(friday.minusDays(1));
		}
	}

	@Test
	@DisplayName("a weekday holiday counts as no session, on the weekend after it and before Monday's first price")
	void aHolidayIsNoSession() {
		LocalDate thursday = LocalDate.of(2026, 12, 24);
		store(thursday.minusDays(1), "100");
		store(thursday, PRICE.toPlainString());

		for (LocalDate day : List.of(thursday.plusDays(1), thursday.plusDays(2), thursday.plusDays(4))) {
			var view = windows.viewFor(Map.of(ISIN, PRICE), day);
			assertThat(view.changesFor(ISIN).get(0).baselineOn()).as("asked on %s", day)
					.isEqualTo(thursday.minusDays(1));
			assertThat(view.previousCloses()).containsEntry(ISIN, new BigDecimal("100"));
		}
	}

	@Test
	@DisplayName("before a new year's first price, year-to-date starts at the old year's last close")
	void yearToDateStartsWithTheYear() {
		store(LocalDate.of(2025, 12, 31), "50");
		store(LocalDate.of(2026, 12, 31), PRICE.toPlainString());

		assertThat(windows.viewFor(Map.of(ISIN, PRICE), LocalDate.of(2027, 1, 1)).changesFor(ISIN))
				.filteredOn(change -> change.window().isYearToDate()).singleElement()
				.satisfies(change -> assertThat(change.baselineOn()).isEqualTo(LocalDate.of(2026, 12, 31)));
	}

	@Test
	@DisplayName("a quote frozen for weeks shows no day change, however well it matches its last bar")
	void aFrozenQuoteHasNoDayChange() {
		store(TODAY.minusDays(22), "100");
		store(TODAY.minusDays(21), PRICE.toPlainString());
		history.capture(List.of(new PriceHistoryRepository.Observation(
				"NL0010273215", new BigDecimal("50"), "EUR")),
				TODAY.minusDays(1), Instant.parse("2026-08-18T12:00:00Z"));

		assertThat(windows.viewFor(Map.of(ISIN, PRICE, "NL0010273215", new BigDecimal("50")), TODAY)
				.previousCloses()).doesNotContainKey(ISIN);
		assertThat(windows.viewFor(Map.of(ISIN, PRICE), TODAY).previousCloses())
				.as("nor when nothing else is asked about").doesNotContainKey(ISIN);
	}
}
