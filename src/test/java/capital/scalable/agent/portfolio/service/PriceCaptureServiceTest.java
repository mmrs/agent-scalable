package capital.scalable.agent.portfolio.service;

import capital.scalable.agent.portfolio.repository.PriceHourRepository;
import capital.scalable.agent.portfolio.repository.PriceTickRepository;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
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
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.portfolio.model.PriceAnomaly;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.repository.MongoPriceHistoryRepository;
import capital.scalable.agent.portfolio.repository.PriceHistoryDocumentRepository;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import capital.scalable.agent.schedule.service.MarketHoursService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The close is the last price observed inside a session — and that must hold whatever the cadence.
 *
 * <p>Cycles reach capture from more than the cron: {@code monitor_run_cycle} is callable at any
 * hour, a boot tick fires whenever the process restarts, and a forced cycle bypasses the breaker.
 *
 * <p>These pin the definition rather than any property of a one-minute schedule, so changing how
 * often the monitor looks cannot quietly change which price counts as the close.
 */
@DisplayName("the day's bar is what the session actually showed")
class PriceCaptureServiceTest {

	private static final String DATABASE = "agent_price_capture_test";

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final String ISIN = "US0378331005";

	/** A Wednesday, so the preceding trading day is an ordinary Tuesday. */
	private static final LocalDate WEDNESDAY = LocalDate.of(2026, 8, 19);

	private static MongoTestSupport.Handle mongo;

	private static PriceHistoryRepository history;

	private static PriceTickRepository ticks;

	private static PriceHourRepository hourly;

	private static PriceCaptureService capture;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		history = new MongoPriceHistoryRepository(
				mongo.repository(PriceHistoryDocumentRepository.class), mongo.template());
		ticks = mongo.repository(PriceTickRepository.class);
		hourly = mongo.repository(PriceHourRepository.class);
		capture = captureWith(LocalTime.of(7, 30), LocalTime.of(23, 0));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void clear() {
		mongo.template().getDb().getCollection("price_history").drop();
		ticks.deleteAll();
		hourly.deleteAll();
	}

	private static PriceCaptureService captureWith(LocalTime open, LocalTime close) {
		PriceProperties prices =
				new PriceProperties(new BigDecimal("35"), new BigDecimal("0.03"),
				List.of(1, 7), 2, Duration.ZERO, "6m", 2, new BigDecimal("90"), Duration.ofDays(30));
		return new PriceCaptureService(history, ticks, hourly, new PriceAnomalyService(prices),
				marketHours(open, close), BERLIN, prices);
	}

	private static MarketHoursService marketHours(LocalTime open, LocalTime close) {
		return marketHours(open, close, "Europe/Berlin");
	}

	private static MarketHoursService marketHours(LocalTime open, LocalTime close, String zone) {
		return new MarketHoursService(new AgentProperties(
				new VerdictProperties(new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
						TestGates.realert("0.7", "0.5", "1.5", "3.0")),
				new AgentProperties.MonitorProperties(Duration.ofMinutes(15)), AgentProperties.IngestProperties.every("0 * * * * *"),
				new AgentProperties.MarketHoursProperties(zone, open, close,
						List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
								DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)),
				null,
				new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")),
						List.of(new BigDecimal("3")), TestGates.RETRACE),
				new AgentProperties.ReportProperties("output",
						2, 25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90))));
	}

	/** An instant on a given Berlin civil day, at a given Berlin wall time. */
	private static Instant berlin(LocalDate day, int hour, int minute) {
		return day.atTime(hour, minute).atZone(BERLIN).toInstant();
	}

	private static Holding held(String price) {
		return new Holding(ISIN, "Apple", "AAPL", new BigDecimal("10"), new BigDecimal(price),
				new BigDecimal("100"), "EUR");
	}

	private static Holding staleHeld(String price) {
		return new Holding(ISIN, "Apple", "AAPL", new BigDecimal("10"), new BigDecimal(price),
				new BigDecimal("100"), "EUR", null, null, true);
	}

	private static WatchItem watched(String isin, String price, boolean stale) {
		return new WatchItem(isin, "Watched", "W", new BigDecimal(price), "EUR", stale);
	}

	private static int observe(String price, LocalDate day, int hour, int minute) {
		return capture.capture(List.of(held(price)), List.of(), berlin(day, hour, minute));
	}

	private PriceBar bar(LocalDate day) {
		return history.on(ISIN, day).orElse(null);
	}

	@Test
	@DisplayName("a cycle inside the session records the day's bar")
	void anInSessionCycleRecordsTheBar() {
		assertThat(observe("100", WEDNESDAY, 10, 0)).isEqualTo(1);

		assertThat(bar(WEDNESDAY)).isNotNull()
				.satisfies(bar -> {
					assertThat(bar.open()).isEqualByComparingTo("100");
					assertThat(bar.close()).isEqualByComparingTo("100");
					assertThat(bar.high()).isEqualByComparingTo("100");
					assertThat(bar.low()).isEqualByComparingTo("100");
					assertThat(bar.anomaly()).isNull();
				});
	}

	@Test
	@DisplayName("the last in-session observation is the close, and only one row exists")
	void theLastObservationOfTheSessionWins() {
		observe("100", WEDNESDAY, 8, 0);
		observe("120", WEDNESDAY, 12, 0);
		observe("110", WEDNESDAY, 22, 59);

		assertThat(mongo.template().getDb().getCollection("price_history").countDocuments())
				.isEqualTo(1);
		assertThat(bar(WEDNESDAY).close()).isEqualByComparingTo("110");
		assertThat(bar(WEDNESDAY).open()).isEqualByComparingTo("100");
	}

	@Test
	@DisplayName("the close does not depend on how often the monitor looks")
	void theCloseIsIndependentOfCadence() {
		// The same session, walked at three very different cadences. The bar must be identical:
		// cadence changes how precise the prices are, never which one is the close.
		List<String> prices = List.of("100", "104", "97", "99", "108", "103");

		for (int step : List.of(1, 5, 60)) {
			clear();
			int minute = 0;
			for (String price : prices) {
				int hour = 8 + (minute / 60);
				capture.capture(List.of(held(price)), List.of(),
						berlin(WEDNESDAY, Math.min(hour, 22), minute % 60));
				minute += step;
			}
			assertThat(bar(WEDNESDAY))
					.as("cadence of %d minute(s) must produce the same bar", step)
					.satisfies(bar -> {
						assertThat(bar.open()).isEqualByComparingTo("100");
						assertThat(bar.close()).isEqualByComparingTo("103");
						assertThat(bar.high()).isEqualByComparingTo("108");
						assertThat(bar.low()).isEqualByComparingTo("97");
					});
		}
	}

	@Test
	@DisplayName("the extremes never narrow, whatever order the observations arrive in")
	void extremesAreOrderIndependent() {
		List<String> prices = new ArrayList<>(List.of("100", "108", "97", "103"));
		Collections.shuffle(prices);

		int minute = 0;
		for (String price : prices) {
			observe(price, WEDNESDAY, 10, minute++);
		}

		assertThat(bar(WEDNESDAY).high()).isEqualByComparingTo("108");
		assertThat(bar(WEDNESDAY).low()).isEqualByComparingTo("97");
	}

	@Test
	@DisplayName("a spike that reverses inside the day still leaves a trace")
	void aReversedSpikeIsStillVisible() {
		observe("100", WEDNESDAY, 9, 0);
		observe("140", WEDNESDAY, 13, 0);
		observe("101", WEDNESDAY, 22, 0);

		PriceBar bar = bar(WEDNESDAY);
		assertThat(bar.high()).isEqualByComparingTo("140");
		assertThat(bar.open()).isEqualByComparingTo("100");
		assertThat(bar.close()).isEqualByComparingTo("101");
		assertThat(bar.high()).isGreaterThan(bar.open()).isGreaterThan(bar.close());
	}

	@Test
	@DisplayName("a cycle before the open, after the close, or at the weekend writes nothing")
	void outOfSessionCyclesWriteNothing() {
		assertThat(observe("100", WEDNESDAY, 7, 0)).isZero();          // before the open
		assertThat(observe("100", WEDNESDAY, 23, 30)).isZero();        // after the close
		assertThat(observe("100", LocalDate.of(2026, 8, 22), 12, 0)).isZero();   // a Saturday
		assertThat(observe("100", LocalDate.of(2026, 8, 23), 12, 0)).isZero();   // a Sunday

		assertThat(mongo.template().getDb().getCollection("price_history").countDocuments())
				.isZero();
	}

	@Test
	@DisplayName("an out-of-session cycle leaves a recorded day exactly as it was")
	void outOfSessionCyclesDoNotDisturbAnExistingRow() {
		observe("110", WEDNESDAY, 22, 59);

		observe("999", WEDNESDAY, 23, 30);
		observe("999", WEDNESDAY, 2, 0);

		assertThat(bar(WEDNESDAY).close()).isEqualByComparingTo("110");
		assertThat(bar(WEDNESDAY).high()).isEqualByComparingTo("110");
	}

	@Test
	@DisplayName("the session boundary decides to the minute")
	void theBoundaryIsExact() {
		assertThat(observe("110", WEDNESDAY, 23, 0)).isEqualTo(1);   // the closing minute counts
		assertThat(observe("999", WEDNESDAY, 23, 1)).isZero();       // the next one does not

		assertThat(bar(WEDNESDAY).close()).isEqualByComparingTo("110");
	}

	@Test
	@DisplayName("capture follows the configured window, not an assumption about the day")
	void aShorterConfiguredSessionIsRespected() {
		PriceCaptureService shortDay = captureWith(LocalTime.of(9, 0), LocalTime.of(17, 30));

		assertThat(shortDay.capture(List.of(held("100")), List.of(), berlin(WEDNESDAY, 8, 0)))
				.isZero();
		assertThat(shortDay.capture(List.of(held("100")), List.of(), berlin(WEDNESDAY, 12, 0)))
				.isEqualTo(1);
		assertThat(shortDay.capture(List.of(held("999")), List.of(), berlin(WEDNESDAY, 18, 0)))
				.isZero();

		assertThat(bar(WEDNESDAY).close()).isEqualByComparingTo("100");
	}

	@Test
	@DisplayName("a session with no observation leaves no row at all")
	void aSessionWithNoObservationLeavesNoRow() {
		assertThat(capture.capture(List.of(), List.of(), berlin(WEDNESDAY, 12, 0))).isZero();

		assertThat(history.on(ISIN, WEDNESDAY)).isEmpty();
	}

	@Test
	@DisplayName("a stale quote is not a close, held or watched")
	void staleQuotesAreNotRecorded() {
		int recorded = capture.capture(List.of(staleHeld("100")),
				List.of(watched("NL0010273215", "50", true), watched("US67066G1040", "60", false)),
				berlin(WEDNESDAY, 12, 0));

		assertThat(recorded).isEqualTo(1);
		assertThat(history.on(ISIN, WEDNESDAY)).isEmpty();
		assertThat(history.on("NL0010273215", WEDNESDAY)).isEmpty();
		assertThat(history.on("US67066G1040", WEDNESDAY)).isPresent();
	}

	@Test
	@DisplayName("an evening observation files under the market's civil day, not UTC's")
	void theCivilDateIsTheMarketZones() {
		// Berlin's 07:30-23:00 never crosses the UTC date line, so the rule is proven where it can
		// actually bite: a market west of UTC, whose evening is already tomorrow in UTC.
		PriceProperties prices =
				new PriceProperties(new BigDecimal("35"), new BigDecimal("0.03"),
				List.of(1, 7), 2, Duration.ZERO, "6m", 2, new BigDecimal("90"), Duration.ofDays(30));
		ZoneId newYork = ZoneId.of("America/New_York");
		PriceCaptureService us = new PriceCaptureService(history, ticks, hourly, new PriceAnomalyService(prices),
				marketHours(LocalTime.of(9, 30), LocalTime.of(20, 0), "America/New_York"),
				newYork, prices);

		// 20:00 in New York on the 19th is 00:00 UTC on the 20th. Filed under the UTC date the
		// whole series would sit one row out, and every window would silently inherit the shift.
		Instant lastTick = LocalDate.of(2026, 8, 19).atTime(20, 0).atZone(newYork).toInstant();
		assertThat(lastTick).isEqualTo(Instant.parse("2026-08-20T00:00:00Z"));

		assertThat(us.capture(List.of(held("100")), List.of(), lastTick)).isEqualTo(1);

		assertThat(history.on(ISIN, LocalDate.of(2026, 8, 19)))
				.as("the session's own civil day owns the bar")
				.isPresent();
		assertThat(history.on(ISIN, LocalDate.of(2026, 8, 20)))
				.as("the UTC date must not claim it")
				.isEmpty();
	}

	@Test
	@DisplayName("the civil day is right on both sides of a daylight-saving change")
	void daylightSavingDoesNotShiftTheDay() {
		// Berlin leaves summer time on 25.10.2026. 21:00 UTC is 23:00 CEST before the change and
		// 22:00 CET after it — the same civil day either way, which is the point.
		LocalDate beforeDst = LocalDate.of(2026, 10, 23);   // a Friday, still CEST
		LocalDate afterDst = LocalDate.of(2026, 10, 26);    // a Monday, now CET

		capture.capture(List.of(held("100")), List.of(),
				beforeDst.atTime(21, 0).atZone(ZoneId.of("UTC")).toInstant());
		capture.capture(List.of(held("200")), List.of(),
				afterDst.atTime(21, 0).atZone(ZoneId.of("UTC")).toInstant());

		assertThat(history.on(ISIN, beforeDst)).isPresent();
		assertThat(history.on(ISIN, afterDst)).isPresent();
	}

	@Test
	@DisplayName("a gap against the preceding trading day is classified on the row")
	void anOvernightSplitIsClassified() {
		LocalDate tuesday = WEDNESDAY.minusDays(1);
		capture.capture(List.of(held("1000")), List.of(), berlin(tuesday, 12, 0));

		observe("100", WEDNESDAY, 12, 0);

		assertThat(bar(WEDNESDAY).anomaly()).isEqualTo(PriceAnomaly.SUSPECTED_SPLIT);
		assertThat(bar(WEDNESDAY).ratio()).isEqualByComparingTo("0.1");
	}

	@Test
	@DisplayName("a first sighting carries no anomaly")
	void aFirstSightingIsNeverFlagged() {
		observe("100", WEDNESDAY, 12, 0);

		assertThat(bar(WEDNESDAY).anomaly()).isNull();
	}

	@Test
	@DisplayName("a gap across a missing day is not judged against a single-day threshold")
	void aMultiDayGapIsNotClassified() {
		// The row exists, but two trading days back — the agent was not running on the Tuesday.
		LocalDate monday = WEDNESDAY.minusDays(2);
		capture.capture(List.of(held("1000")), List.of(), berlin(monday, 12, 0));

		observe("100", WEDNESDAY, 12, 0);

		assertThat(bar(WEDNESDAY).anomaly())
				.as("a move spanning several days cannot be judged as one night's")
				.isNull();
	}

	@Test
	@DisplayName("the weekend is not a gap: Monday is judged against Friday")
	void mondayIsJudgedAgainstFriday() {
		LocalDate friday = LocalDate.of(2026, 8, 21);
		LocalDate monday = LocalDate.of(2026, 8, 24);
		capture.capture(List.of(held("1000")), List.of(), berlin(friday, 12, 0));

		capture.capture(List.of(held("100")), List.of(), berlin(monday, 12, 0));

		assertThat(history.on(ISIN, monday)).get()
				.extracting(PriceBar::anomaly)
				.isEqualTo(PriceAnomaly.SUSPECTED_SPLIT);
	}

	@Test
	@DisplayName("coverage counts the rows inside the window, not the ones before it")
	void coverageCountsInsideTheWindow() {
		history.seed(ISIN, Map.of(
				LocalDate.of(2026, 5, 1), new BigDecimal("90"),
				LocalDate.of(2026, 8, 17), new BigDecimal("100"),
				LocalDate.of(2026, 8, 18), new BigDecimal("101")),
				"EUR", Instant.parse("2026-08-19T10:00:00Z"), "6m");

		Map<String, PriceHistoryRepository.Coverage> held =
				history.coverage(List.of(ISIN), LocalDate.of(2026, 8, 1));

		assertThat(held.get(ISIN).rows())
				.as("the May row is older than the window asked about")
				.isEqualTo(2);
		assertThat(held.get(ISIN).seededFrom())
				.as("the stamp is read from the oldest row overall, which sits before the window")
				.isEqualTo("6m");
		assertThat(held.get(ISIN).earliest())
				.as("and the stamp needs its date: a floor is only a floor relative to the ask")
				.isEqualTo(LocalDate.of(2026, 5, 1));
	}

	@Test
	@DisplayName("the broker's floor is stamped even when the day is already stored")
	void theFloorIsStampedOnDaysAlreadyHeld() {
		// The instrument this exists for: a young listing whose whole short history was seeded
		// on an earlier pass. Every day comes back already held, so nothing is inserted — and a
		// stamp written only on insert would never be written, leaving it re-fetched forever.
		Map<LocalDate, BigDecimal> closes = Map.of(
				LocalDate.of(2026, 8, 17), new BigDecimal("100"),
				LocalDate.of(2026, 8, 18), new BigDecimal("101"));
		Instant at = Instant.parse("2026-08-19T10:00:00Z");
		history.seed(ISIN, closes, "EUR", at, "3m");

		assertThat(history.seed(ISIN, closes, "EUR", at, "6m"))
				.as("a second seed writes no new days")
				.isZero();

		assertThat(history.coverage(List.of(ISIN), LocalDate.of(2026, 1, 1)).get(ISIN).seededFrom())
				.as("but it does record that a 6m request returned nothing older")
				.isEqualTo("6m");
	}

	@Test
	@DisplayName("an unreadable oldest point does not cost the whole seed its stamp")
	void anUnreadableOldestStillStamps() {
		// The broker's series starts with a point that has no usable price. It is skipped, as it
		// must be — but the stamp has to move to the oldest day actually written, or the seed
		// records nothing and this instrument is asked again on every tick, forever.
		Map<LocalDate, BigDecimal> closes = new java.util.HashMap<>();
		closes.put(LocalDate.of(2026, 8, 17), null);
		closes.put(LocalDate.of(2026, 8, 18), new BigDecimal("100"));
		closes.put(LocalDate.of(2026, 8, 19), new BigDecimal("101"));

		history.seed(ISIN, closes, "EUR", Instant.parse("2026-08-20T10:00:00Z"), "6m");

		assertThat(history.on(ISIN, LocalDate.of(2026, 8, 17)))
				.as("the unreadable day is still not written")
				.isEmpty();
		assertThat(history.coverage(List.of(ISIN), LocalDate.of(2026, 1, 1)).get(ISIN).seededFrom())
				.as("and the stamp landed on 18.08, the oldest day that was")
				.isEqualTo("6m");
	}

	@Test
	@DisplayName("an empty answer is recorded against the rows already held")
	void markAskedStampsTheOldestRowHeld() {
		// The instrument holds days the monitor captured, but the broker has no chart history for
		// it. There is nothing to seed, so the stamp has to land on what is already there.
		capture.capture(List.of(held("100")), List.of(), berlin(WEDNESDAY, 12, 0));
		capture.capture(List.of(held("101")), List.of(), berlin(WEDNESDAY.plusDays(1), 12, 0));

		assertThat(history.markAsked(ISIN, "6m", Instant.parse("2026-08-20T10:00:00Z"))).isTrue();

		assertThat(history.coverage(List.of(ISIN), LocalDate.of(2026, 1, 1)).get(ISIN).seededFrom())
				.as("the oldest row carries it, the same place a seed would have put it")
				.isEqualTo("6m");
		assertThat(history.coverage(List.of(ISIN), LocalDate.of(2026, 1, 1)).get(ISIN).askedAt())
				.isEqualTo(Instant.parse("2026-08-20T10:00:00Z"));
		assertThat(history.on(ISIN, WEDNESDAY.plusDays(1))).get()
				.extracting(PriceBar::close)
				.as("and no other row is touched")
				.isEqualTo(new BigDecimal("101"));
	}

	@Test
	@DisplayName("with nothing stored there is nothing to mark, and it says so")
	void markAskedOnAnEmptyInstrument() {
		// Not a silent success: an instrument added outside market hours has no captured row yet,
		// so the caller has to know the answer was not recorded and will be asked again.
		assertThat(history.markAsked("NOTHING", "6m", Instant.parse("2026-08-20T10:00:00Z"))).isFalse();
	}

	@Test
	@DisplayName("an instrument with no rows at all is simply absent")
	void anUnknownInstrumentIsAbsent() {
		assertThat(history.coverage(List.of("NOTHING"), LocalDate.of(2026, 1, 1))).isEmpty();
	}

	@Test
	@DisplayName("each cycle in the session keeps its prices, and one outside it keeps none")
	void eachCycleKeepsItsPrices() {
		observe("100", WEDNESDAY, 10, 0);
		observe("101", WEDNESDAY, 10, 1);
		observe("99", WEDNESDAY, 23, 30);

		assertThat(ticks.findAll()).extracting(tick -> tick.prices().get(ISIN).bigDecimalValue().toPlainString())
				.containsExactlyInAnyOrder("100", "101");
		assertThat(hourly.findAll()).as("the hour keeps its last").singleElement()
				.satisfies(hour -> assertThat(hour.prices().get(ISIN).bigDecimalValue()).isEqualByComparingTo("101"));
	}

	@Test
	@DisplayName("a name missing from the hour's last cycle keeps the price it had in that hour")
	void hourKeepsANameThatWentStale() {
		observe("100", WEDNESDAY, 10, 0);
		hourly.save(new capital.scalable.agent.portfolio.entity.PriceHourEntity(hourly.findAll().getFirst().id(),
				berlin(WEDNESDAY, 10, 0), java.util.Map.of("STALE", new org.bson.types.Decimal128(7))));

		observe("101", WEDNESDAY, 10, 1);

		assertThat(hourly.findAll()).singleElement().satisfies(hour -> assertThat(hour.prices()).hasSize(2)
				.containsEntry("STALE", new org.bson.types.Decimal128(7)));
	}

	@Test
	@DisplayName("a cycle whose minute prices cannot be stored still records the day's bar")
	void aLostTickCostsNoBar() {
		PriceTickRepository broken = org.mockito.Mockito.mock(PriceTickRepository.class);
		org.mockito.Mockito.when(broken.save(org.mockito.ArgumentMatchers.any())).thenThrow(new IllegalStateException("full"));
		PriceProperties prices = new PriceProperties(new BigDecimal("35"), new BigDecimal("0.03"),
				List.of(1, 7), 2, Duration.ZERO, "6m", 2, new BigDecimal("90"), Duration.ofDays(30));

		new PriceCaptureService(history, broken, hourly, new PriceAnomalyService(prices),
				marketHours(LocalTime.of(7, 30), LocalTime.of(23, 0)), BERLIN, prices)
				.capture(List.of(held("100")), List.of(), berlin(WEDNESDAY, 10, 0));

		assertThat(bar(WEDNESDAY).close()).isEqualByComparingTo("100");
	}
}
