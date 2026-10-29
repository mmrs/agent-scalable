package capital.scalable.agent.reports.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.TestGates;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.EarningsReactionProperties;
import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.market.repository.EarningsCalendarDocumentRepository;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Entry;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Refresh;
import capital.scalable.agent.market.repository.EarningsHistoryDocumentRepository;
import capital.scalable.agent.market.repository.EarningsHistoryRepository.Quarter;
import capital.scalable.agent.market.repository.EarningsRefreshDocumentRepository;
import capital.scalable.agent.market.repository.MongoEarningsCalendarRepository;
import capital.scalable.agent.market.repository.MongoEarningsHistoryRepository;
import capital.scalable.agent.portfolio.model.PriceAnomaly;
import capital.scalable.agent.portfolio.repository.MongoPriceHistoryRepository;
import capital.scalable.agent.portfolio.repository.PriceHistoryDocumentRepository;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.reports.model.EarningsReactionReport;
import capital.scalable.agent.reports.model.EarningsReactionReport.EpsCheck;
import capital.scalable.agent.reports.model.EarningsReactionReport.Event;
import capital.scalable.agent.reports.model.EarningsReactionReport.State;
import capital.scalable.agent.reports.model.EarningsReactionReport.Tag;
import capital.scalable.agent.reports.model.EarningsReactionReport.Window;
import capital.scalable.agent.schedule.service.MarketHoursService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Windows measured from stored bars, on real Mongo.
 *
 * <p>"Now" is Friday 23.10.2026 at 23:30 Berlin, after the 23:00 close, so 23.10 is the last
 * closed session. Friday 16.10 carries no bar for any instrument and so reads as a holiday.
 */
@DisplayName("the earnings reaction is measured from the close before the report")
class EarningsReactionServiceTest {

	private static final String DATABASE = "agent_earnings_reaction_test";

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-23T21:30:00Z"), BERLIN);

	private static final LocalDate FIRST_BAR = LocalDate.of(2026, 7, 1);

	private static final LocalDate LAST_CLOSED = LocalDate.of(2026, 10, 23);

	private static final LocalDate HOLIDAY = LocalDate.of(2026, 10, 16);

	/** An instrument with no passed report, there only so a day has bars without the reporter. */
	private static final String OTHER = "XX0000000000";

	private static final PortfolioService.Stamp STAMP =
			new PortfolioService.Stamp(SessionMode.READ_ONLY, "SUGGEST", "EUR");

	private static MongoTestSupport.Handle mongo;

	private static MongoEarningsCalendarRepository calendar;

	private static PriceHistoryRepository history;

	private static MongoEarningsHistoryRepository quarters;

	private static EarningsReactionService reactions;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		calendar = new MongoEarningsCalendarRepository(
				mongo.repository(EarningsCalendarDocumentRepository.class),
				mongo.repository(EarningsRefreshDocumentRepository.class));
		history = new MongoPriceHistoryRepository(
				mongo.repository(PriceHistoryDocumentRepository.class), mongo.template());
		quarters = new MongoEarningsHistoryRepository(
				mongo.repository(EarningsHistoryDocumentRepository.class));
		reactions = new EarningsReactionService(calendar, quarters, history, marketHours(),
				new EarningsReactionProperties(List.of(1, 5, 10, 20, 30, 90), 30, List.of(1, 5),
						Duration.ofDays(7), new BigDecimal("3"), 2),
				CLOCK, BERLIN);
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void clear() {
		mongo.dropDatabase();
		bars(OTHER, "50");
		// Followed, so its bars are read, but its only report is still ahead.
		report("OTHER", OTHER, LocalDate.of(2027, 1, 20), ReportTime.UNKNOWN, "1", null);
	}

	private static MarketHoursService marketHours() {
		return new MarketHoursService(new AgentProperties(
				new VerdictProperties(new BigDecimal("7.0"), new BigDecimal("-10.0"), null,
						TestGates.realert("0.7", "0.5", "1.5", "3.0")),
				new AgentProperties.MonitorProperties(Duration.ofMinutes(1), Duration.ofMinutes(15)),
				new AgentProperties.MarketHoursProperties("Europe/Berlin", LocalTime.of(6, 0),
						LocalTime.of(23, 0),
						List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
								DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)),
				null,
				new AgentProperties.WatchProperties(true, List.of(new BigDecimal("5")),
						List.of(new BigDecimal("3")), TestGates.RETRACE),
				new AgentProperties.ReportProperties("output", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "yyyyMMdd", "'Earnings Reaction.html'",
						2, 25, Duration.ofDays(365)),
				new AgentProperties.UsageProperties(Duration.ofDays(90))));
	}

	/** A flat close on every weekday from the first bar through the last closed day, holiday aside. */
	private static void bars(String isin, String close) {
		for (LocalDate day = FIRST_BAR; !day.isAfter(LAST_CLOSED); day = day.plusDays(1)) {
			if (day.getDayOfWeek().getValue() <= 5 && !day.equals(HOLIDAY)) {
				close(isin, day, close);
			}
		}
	}

	private static void close(String isin, LocalDate day, String close) {
		history.capture(List.of(new PriceHistoryRepository.Observation(isin, new BigDecimal(close),
				"EUR")), day, Instant.parse("2026-10-23T12:00:00Z"));
	}

	private static void split(String isin, LocalDate day, String close) {
		history.capture(List.of(new PriceHistoryRepository.Observation(isin, new BigDecimal(close),
				"EUR", PriceAnomaly.SUSPECTED_SPLIT, new BigDecimal("0.5"))), day,
				Instant.parse("2026-10-23T12:00:00Z"));
	}

	private static void deleteBar(String isin, LocalDate day) {
		mongo.template().getCollection("price_history")
				.deleteOne(new Document("_id", isin + "|" + day));
	}

	private static void report(String symbol, String isin, LocalDate date, ReportTime time,
			String estimate, String actual) {
		calendar.upsert(List.of(new Entry(symbol, isin, symbol + " Inc", date,
				Objects.isNull(estimate) ? null : new BigDecimal(estimate),
				Objects.isNull(actual) ? null : new BigDecimal(actual), time,
				Instant.parse("2026-10-23T06:00:00Z"))));
	}

	/** Quarters as {@code period, estimate, actual} triples, newest first. */
	private static void quarters(String symbol, String isin, String... triples) {
		List<Quarter> list = new ArrayList<>();
		for (int i = 0; i < triples.length; i += 3) {
			list.add(new Quarter(LocalDate.parse(triples[i]), new BigDecimal(triples[i + 1]),
					new BigDecimal(triples[i + 2])));
		}
		quarters.merge(symbol, isin, list, Instant.parse("2026-10-23T06:00:00Z"));
	}

	private static void swept(List<String> swept, List<String> held) {
		calendar.writeRefresh(new Refresh(Instant.parse("2026-10-23T07:00:00Z"), swept.size(), 0,
				List.of(), swept, LAST_CLOSED.plusDays(300), List.of(), held));
	}

	private static List<Event> events() {
		EarningsReactionReport report = reactions.build(STAMP);
		List<Event> all = new ArrayList<>(report.active());
		report.history().forEach(group -> all.addAll(group.events()));
		return all;
	}

	private static Event only() {
		assertThat(events()).hasSize(1);
		return events().get(0);
	}

	private static Window window(Event event, int days) {
		return event.windows().stream().filter(w -> w.days() == days).findFirst().orElseThrow();
	}

	@Test
	@DisplayName("neither the measurement nor the report writer can reach the broker or the provider")
	void noBrokerNoProvider() {
		for (Class<?> type : List.of(EarningsReactionService.class,
				EarningsReactionReportService.class)) {
			assertThat(type.getDeclaredConstructors()).allSatisfy(constructor ->
					assertThat(constructor.getParameterTypes()).as(type.getSimpleName())
							.doesNotContain(ScClient.class, FinanceClient.class));
		}
	}

	@Test
	@DisplayName("after the close: base the day before, day 1 the day after, spanning two sessions")
	void afterTheClose() {
		bars("US1", "100");
		close("US1", LocalDate.of(2026, 10, 14), "110");
		report("AAA", "US1", LocalDate.of(2026, 10, 13), ReportTime.AFTER_CLOSE, "1", "1.1");

		Event event = only();

		assertThat(event.baseOn()).isEqualTo(LocalDate.of(2026, 10, 12));
		assertThat(event.dayOne()).isEqualTo(LocalDate.of(2026, 10, 14));
		assertThat(event.spansSessions()).isEqualTo(2);
		assertThat(window(event, 1).endsOn()).isEqualTo(LocalDate.of(2026, 10, 14));
		assertThat(window(event, 1).percent()).isEqualByComparingTo("10");
	}

	@Test
	@DisplayName("before the open: the reporting date is day 1")
	void beforeTheOpen() {
		bars("US1", "100");
		close("US1", LocalDate.of(2026, 10, 13), "105");
		report("AAA", "US1", LocalDate.of(2026, 10, 13), ReportTime.BEFORE_OPEN, "1", "1.1");

		Event event = only();

		assertThat(event.dayOne()).isEqualTo(LocalDate.of(2026, 10, 13));
		assertThat(event.spansSessions()).isEqualTo(1);
		assertThat(window(event, 1).percent()).isEqualByComparingTo("5");
	}

	@Test
	@DisplayName("unknown timing is measured as after the close")
	void unknownTiming() {
		bars("US1", "100");
		report("AAA", "US1", LocalDate.of(2026, 10, 13), ReportTime.UNKNOWN, "1", "1.1");

		Event event = only();

		assertThat(event.timingUnknown()).isTrue();
		assertThat(event.dayOne()).isEqualTo(LocalDate.of(2026, 10, 14));
	}

	@Test
	@DisplayName("a weekend is not counted, and a weekday with no bar anywhere is a holiday")
	void weekendAndHoliday() {
		bars("US1", "100");
		report("AAA", "US1", LocalDate.of(2026, 10, 8), ReportTime.BEFORE_OPEN, "1", "1.1");
		report("BBB", "US2", LocalDate.of(2026, 10, 15), ReportTime.AFTER_CLOSE, "1", "1.1");
		bars("US2", "100");

		Event thursday = events().stream().filter(e -> e.symbol().equals("AAA")).findFirst()
				.orElseThrow();
		Event beforeHoliday = events().stream().filter(e -> e.symbol().equals("BBB")).findFirst()
				.orElseThrow();

		// Thu 08.10 is day 1, so day 5 is Wed 14.10, the weekend skipped.
		assertThat(window(thursday, 5).endsOn()).isEqualTo(LocalDate.of(2026, 10, 14));
		// After Thursday's close, with Friday shut: day 1 is Monday.
		assertThat(beforeHoliday.dayOne()).isEqualTo(LocalDate.of(2026, 10, 19));
	}

	@Test
	@DisplayName("one instrument's missing bar reads as unavailable, not as a closed day")
	void oneInstrumentsGap() {
		bars("US1", "100");
		deleteBar("US1", LocalDate.of(2026, 10, 14));
		report("AAA", "US1", LocalDate.of(2026, 10, 13), ReportTime.AFTER_CLOSE, "1", "1.1");

		Event event = only();

		assertThat(event.dayOne()).isEqualTo(LocalDate.of(2026, 10, 14));
		assertThat(window(event, 1).state()).isEqualTo(State.NO_END_BAR);
		assertThat(window(event, 5).state()).isEqualTo(State.MEASURED);
	}

	@Test
	@DisplayName("a missing base bar leaves every window unavailable")
	void missingBase() {
		bars("US1", "100");
		deleteBar("US1", LocalDate.of(2026, 10, 12));
		report("AAA", "US1", LocalDate.of(2026, 10, 13), ReportTime.AFTER_CLOSE, "1", "1.1");

		assertThat(only().windows()).extracting(Window::state)
				.containsOnly(State.NO_BASE_BAR, State.NOT_YET);
	}

	@Test
	@DisplayName("a split on day 8 suppresses the windows crossing it and no others")
	void splitOnDayEight() {
		bars("US1", "100");
		// Before the open on Mon 03.08: day 8 is Wed 12.08.
		report("AAA", "US1", LocalDate.of(2026, 8, 3), ReportTime.BEFORE_OPEN, "1", "1.1");
		split("US1", LocalDate.of(2026, 8, 12), "50");

		Event event = only();

		assertThat(window(event, 1).state()).isEqualTo(State.MEASURED);
		assertThat(window(event, 5).state()).isEqualTo(State.MEASURED);
		assertThat(List.of(window(event, 10), window(event, 20), window(event, 30)))
				.extracting(Window::state).containsOnly(State.SUSPECTED_SPLIT);
	}

	@Test
	@DisplayName("windows not yet reached say so, and the event stays Active until day 30 closes")
	void notYetAndActive() {
		bars("US1", "100");
		report("AAA", "US1", LocalDate.of(2026, 10, 20), ReportTime.AFTER_CLOSE, "1", "1.1");

		EarningsReactionReport report = reactions.build(STAMP);

		assertThat(report.active()).hasSize(1);
		assertThat(report.history()).isEmpty();
		Event event = report.active().get(0);
		assertThat(window(event, 1).state()).isEqualTo(State.MEASURED);
		assertThat(window(event, 5).state()).isEqualTo(State.NOT_YET);
		assertThat(window(event, 30).endsOn()).isAfter(LAST_CLOSED);
	}

	@Test
	@DisplayName("an event moves to History once its 30th day has closed")
	void movesToHistory() {
		bars("US1", "100");
		report("AAA", "US1", LocalDate.of(2026, 8, 3), ReportTime.BEFORE_OPEN, "1", "1.1");

		EarningsReactionReport report = reactions.build(STAMP);

		assertThat(report.active()).isEmpty();
		assertThat(report.history()).singleElement()
				.satisfies(group -> assertThat(group.events()).hasSize(1));
	}

	@Test
	@DisplayName("the 90-day column keeps filling in after the event has moved to History")
	void ninetyDaysInHistory() {
		bars("US1", "100");
		report("AAA", "US1", LocalDate.of(2026, 8, 3), ReportTime.BEFORE_OPEN, "1", "1.1");

		EarningsReactionReport report = reactions.build(STAMP);

		assertThat(report.active()).isEmpty();
		Event event = report.history().get(0).events().get(0);
		assertThat(window(event, 30).state()).isEqualTo(State.MEASURED);
		assertThat(window(event, 90).state()).isEqualTo(State.NOT_YET);
		assertThat(report.windows()).endsWith(90);
	}

	@Test
	@DisplayName("each row and group names the next stored report date, or says none is held")
	void nextReportDate() {
		bars("US1", "100");
		bars("US2", "100");
		report("AAA", "US1", LocalDate.of(2026, 8, 3), ReportTime.BEFORE_OPEN, "1", "1.1");
		report("AAA", "US1", LocalDate.of(2026, 11, 4), ReportTime.AFTER_CLOSE, "1", null);
		report("AAA", "US1", LocalDate.of(2027, 2, 3), ReportTime.AFTER_CLOSE, "1", null);
		report("BBB", "US2", LocalDate.of(2026, 10, 20), ReportTime.AFTER_CLOSE, "1", "1");

		EarningsReactionReport report = reactions.build(STAMP);

		assertThat(report.history().get(0).nextReport()).isEqualTo(LocalDate.of(2026, 11, 4));
		assertThat(report.active().get(0).nextReport()).isNull();
		assertThat(report.next(null)).isEqualTo("no next date held");
		assertThat(report.next(LocalDate.of(2026, 11, 4))).isEqualTo("next 04.11.2026");
	}

	@Test
	@DisplayName("a row stored before the EPS currency borrows its symbol's newest one")
	void olderRowBorrowsTheCurrency() {
		bars("US1", "100");
		report("TSM", "US1", LocalDate.of(2026, 8, 3), ReportTime.BEFORE_OPEN, "29", "30");
		calendar.upsert(List.of(new Entry("TSM", "US1", "TSM Inc", LocalDate.of(2027, 1, 13),
				new BigDecimal("32"), null, ReportTime.UNKNOWN, "TWD",
				Instant.parse("2026-10-23T06:00:00Z"))));
		bars("US2", "100");
		report("BBB", "US2", LocalDate.of(2026, 8, 3), ReportTime.BEFORE_OPEN, "1", "1");

		EarningsReactionReport report = reactions.build(STAMP);

		assertThat(report.history()).flatExtracting(EarningsReactionReport.InstrumentHistory::events)
				.extracting(EarningsReactionReport.Event::symbol,
						EarningsReactionReport.Event::epsCurrency)
				.contains(tuple("TSM", "TWD"), tuple("BBB", null));
	}

	@Test
	@DisplayName("a rescheduled date that passed is set aside for the later one with an actual")
	void rescheduledDateSetAside() {
		bars("US1", "100");
		report("NKE", "US1", LocalDate.of(2026, 9, 28), ReportTime.UNKNOWN, "0.4444", null);
		report("NKE", "US1", LocalDate.of(2026, 10, 1), ReportTime.AFTER_CLOSE, "0.4364", "0.48");

		EarningsReactionReport report = reactions.build(STAMP);

		assertThat(events()).extracting(Event::reportedOn).containsExactly(LocalDate.of(2026, 10, 1));
		assertThat(report.coverage().setAside()).isEqualTo(1);
	}

	@Test
	@DisplayName("of two adjacent dates, the one carrying the actual is measured")
	void adjacentDates() {
		bars("US1", "100");
		report("2330.TW", "US1", LocalDate.of(2026, 10, 14), ReportTime.BEFORE_OPEN, "28.9726", null);
		report("2330.TW", "US1", LocalDate.of(2026, 10, 15), ReportTime.BEFORE_OPEN, "29.241",
				"148.94339999999997");

		Event event = only();

		assertThat(event.reportedOn()).isEqualTo(LocalDate.of(2026, 10, 15));
		assertThat(event.epsActual()).isEqualByComparingTo("148.94339999999997");
		assertThat(window(event, 1).state()).isEqualTo(State.MEASURED);
	}

	@Test
	@DisplayName("an actual several times every earlier quarter is flagged, both figures and windows kept")
	void offTheStocksOwnScale() {
		bars("US1", "100");
		// TSMC as the provider gave it on 19.10.2026: both endpoints carry 148.94.
		report("TSM", "US1", LocalDate.of(2026, 10, 15), ReportTime.BEFORE_OPEN, "29.241",
				"148.94339999999997");
		quarters("TSM", "US1", "2026-09-30", "29.241", "148.94339999999997",
				"2026-06-30", "24.5662", "27.25", "2026-03-31", "21.1379", "22.077",
				"2025-12-31", "18.5437", "19.51");

		Event event = only();

		assertThat(event.epsCheck()).isEqualTo(EpsCheck.NOT_COMPARABLE);
		assertThat(event.epsComparable()).isFalse();
		assertThat(event.epsEstimate()).isEqualByComparingTo("29.241");
		assertThat(window(event, 1).state()).isEqualTo(State.MEASURED);
		assertThat(reactions.build(STAMP).coverage().epsNotComparable()).isEqualTo(1);
	}

	@Test
	@DisplayName("a report stored under a since-corrected symbol finds the quarters by ISIN")
	void quartersFoundByIsin() {
		bars("US1", "100");
		report("2330.TW", "US1", LocalDate.of(2026, 10, 15), ReportTime.BEFORE_OPEN, "29.241",
				"148.94339999999997");
		quarters("TSM", "US1", "2026-06-30", "24.5662", "27.25", "2026-03-31", "21.1379", "22.077",
				"2025-12-31", "18.5437", "19.51");

		assertThat(only().epsCheck()).isEqualTo(EpsCheck.NOT_COMPARABLE);
	}

	@Test
	@DisplayName("a deep miss on a small estimate is a result when the stock has earned that much before")
	void realMissIsConsistent() {
		bars("US1", "100");
		// Canadian Solar on 27.08.2026, flagged by the old estimate-only rule.
		report("CSIQ", "US1", LocalDate.of(2026, 8, 27), ReportTime.BEFORE_OPEN, "-0.11", "-1.4");
		quarters("CSIQ", "US1", "2026-06-30", "-0.11", "-1.4", "2026-03-31", "-0.8815", "-0.71",
				"2025-12-31", "-0.6194", "-1.275", "2025-09-30", "-0.4973", "-0.07");

		assertThat(only().epsCheck()).isEqualTo(EpsCheck.CONSISTENT);
	}

	@Test
	@DisplayName("the quarter the report covers is not part of its own yardstick")
	void coveredQuarterLeftOut() {
		bars("US1", "100");
		// Lenovo on 13.08.2026: the calendar says 1.78, the earlier quarters about 0.04.
		report("LNVGY", "US1", LocalDate.of(2026, 8, 13), ReportTime.UNKNOWN, "0.0216", "1.78");
		quarters("LNVGY", "US1", "2026-06-30", "0.0216", "1.78", "2026-03-31", "0.0239", "0.038",
				"2025-12-31", "0.0332", "0.039", "2025-09-30", "0.0326", "0.025");

		assertThat(only().epsCheck()).isEqualTo(EpsCheck.NOT_COMPARABLE);
	}

	@Test
	@DisplayName("a fall far below every earlier quarter is never flagged")
	void collapseIsAResult() {
		bars("US1", "100");
		report("AAA", "US1", LocalDate.of(2026, 10, 13), ReportTime.AFTER_CLOSE, "2", "0.01");
		quarters("AAA", "US1", "2026-06-30", "1.9", "2.1", "2026-03-31", "1.8", "2",
				"2025-12-31", "1.7", "1.9");

		assertThat(only().epsCheck()).isEqualTo(EpsCheck.CONSISTENT);
	}

	@Test
	@DisplayName("with no earlier quarter held, the pair reads as unchecked and is counted")
	void noHistoryIsUnchecked() {
		bars("US1", "100");
		report("TSM", "US1", LocalDate.of(2026, 10, 15), ReportTime.BEFORE_OPEN, "29.241",
				"148.94339999999997");

		Event event = only();

		assertThat(event.epsCheck()).isEqualTo(EpsCheck.NOT_CHECKED);
		assertThat(event.epsComparable()).isTrue();
		assertThat(reactions.build(STAMP).coverage().epsNotChecked()).isEqualTo(1);
	}

	@Test
	@DisplayName("a passed entry with no actual and no neighbour is measured as held")
	void lonePassedEntry() {
		bars("US1", "100");
		report("BP", "US1", LocalDate.of(2026, 10, 13), ReportTime.UNKNOWN, "0.4236", null);

		Event event = only();

		assertThat(event.epsActual()).isNull();
		assertThat(reactions.build(STAMP).coverage().withoutActual()).isEqualTo(1);
	}

	@Test
	@DisplayName("a loss against an expected profit is a result, not a scale mismatch")
	void signChangeIsComparable() {
		bars("US1", "100");
		report("AAA", "US1", LocalDate.of(2026, 10, 13), ReportTime.AFTER_CLOSE, "0.5", "-2");
		quarters("AAA", "US1", "2026-06-30", "0.4", "0.9", "2026-03-31", "0.3", "-0.8",
				"2025-12-31", "0.2", "0.6");

		assertThat(only().epsCheck()).isEqualTo(EpsCheck.CONSISTENT);
	}

	@Test
	@DisplayName("one earlier quarter is too thin a yardstick, so the pair reads as unchecked")
	void singleEarlierQuarterIsUnchecked() {
		bars("US1", "100");
		// SpaceX on 20.10.2026: a first profit of 0.35 after its only earlier quarter, -0.09.
		report("SPCX", "US1", LocalDate.of(2026, 10, 20), ReportTime.AFTER_CLOSE, "0.1361", "0.35");
		quarters("SPCX", "US1", "2026-09-30", "0.1361", "0.35", "2026-06-30", "-0.2635", "-0.09");

		assertThat(only().epsCheck()).isEqualTo(EpsCheck.NOT_CHECKED);
	}

	@Test
	@DisplayName("tags come from the last sweep: held, watched, and a sold name no longer followed")
	void tagsFromTheSweep() {
		bars("US1", "100");
		bars("US2", "100");
		bars("US3", "100");
		report("HELD", "US1", LocalDate.of(2026, 10, 13), ReportTime.AFTER_CLOSE, "1", "1");
		report("WATCH", "US2", LocalDate.of(2026, 10, 13), ReportTime.AFTER_CLOSE, "1", "1");
		report("SOLD", "US3", LocalDate.of(2026, 10, 13), ReportTime.AFTER_CLOSE, "1", "1");
		swept(List.of("HELD", "WATCH"), List.of("HELD"));

		EarningsReactionReport report = reactions.build(STAMP);

		assertThat(events()).extracting(Event::symbol, Event::tag).containsExactlyInAnyOrder(
				tuple("HELD", Tag.HELD),
				tuple("WATCH", Tag.WATCHED),
				tuple("SOLD", Tag.NOT_FOLLOWED));
		// 07:00 UTC is 09:00 in Berlin summer time, which is how the page states it.
		assertThat(report.tagsAsOf()).isEqualTo(LocalDateTime.of(2026, 10, 23, 9, 0));
	}

	@Test
	@DisplayName("with no recorded split every tag reads unknown, none as no longer followed")
	void tagsUnknownWithoutTheSplit() {
		bars("US1", "100");
		report("AAA", "US1", LocalDate.of(2026, 10, 13), ReportTime.AFTER_CLOSE, "1", "1");
		calendar.writeRefresh(new Refresh(Instant.parse("2026-10-23T07:00:00Z"), 1, 0, List.of(),
				List.of("AAA"), LAST_CLOSED.plusDays(300), List.of()));

		EarningsReactionReport report = reactions.build(STAMP);

		assertThat(only().tag()).isEqualTo(Tag.UNKNOWN);
		assertThat(report.tagsAsOf()).isNull();
	}

	@Test
	@DisplayName("the digest's windows are those that closed on the day asked about, held first")
	void closedOnADay() {
		bars("US1", "100");
		bars("US2", "100");
		bars("US3", "100");
		close("US1", LocalDate.of(2026, 10, 21), "90");
		report("WATCH", "US2", LocalDate.of(2026, 10, 20), ReportTime.AFTER_CLOSE, "1", "1");
		report("HELD", "US1", LocalDate.of(2026, 10, 20), ReportTime.AFTER_CLOSE, "1", "1");
		// After Tuesday 13.10's close: day 1 is 14.10, and Friday 16.10 is shut, so day 5 is 21.10.
		report("WEEK", "US3", LocalDate.of(2026, 10, 13), ReportTime.AFTER_CLOSE, "1", "1");
		swept(List.of("HELD", "WATCH", "WEEK"), List.of("HELD"));

		List<EarningsReactionService.Closed> closed =
				reactions.closedOn(LocalDate.of(2026, 10, 21), List.of(1, 5));

		assertThat(closed).extracting(c -> c.event().symbol(), c -> c.window().days())
				.containsExactly(tuple("HELD", 1),
						tuple("WATCH", 1),
						tuple("WEEK", 5));
		assertThat(closed.get(0).window().percent()).isEqualByComparingTo("-10");
	}
}
