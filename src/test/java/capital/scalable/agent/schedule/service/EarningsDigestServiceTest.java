package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.exception.MarketDataException;
import capital.scalable.agent.portfolio.service.PortfolioService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** What one digest pass looks at, and what it decides to say about it. */
class EarningsDigestServiceTest {

	private static final LocalDate MONDAY = LocalDate.of(2026, 8, 10);

	/** Returns a calendar entry only for the symbols and dates the test named. */
	private static final class ScriptedFinance extends FinanceClient {

		private final Map<String, LocalDate> reporting;

		private final Map<String, BigDecimal> quotes = new HashMap<>();

		private final List<String> quoted = new ArrayList<>();

		private boolean available = true;

		ScriptedFinance(Map<String, LocalDate> reporting) {
			super("a-key", Duration.ofSeconds(1));
			this.reporting = reporting;
		}

		Map<String, LocalDate> reporting() {
			return this.reporting;
		}

		@Override
		public boolean isAvailable() {
			return this.available;
		}

		@Override
		public Optional<Earnings> earnings(String symbol, LocalDate date) {
			if (!date.equals(this.reporting.get(symbol))) {
				return Optional.empty();
			}
			return Optional.of(new Earnings(symbol, date, false, new BigDecimal("1.5"), null));
		}

		@Override
		public Quote quote(String symbol) {
			this.quoted.add(symbol);
			BigDecimal previous = this.quotes.get(symbol);
			return new Quote(symbol, new BigDecimal("110"), previous);
		}
	}

	/** A portfolio whose snapshot the test dictates; no broker is ever constructed. */
	private static final class ScriptedPortfolio extends PortfolioService {

		private final Snapshot snapshot;

		ScriptedPortfolio(List<Holding> holdings, List<WatchItem> watchlist) {
			super(null, null, null, null, null, "EUR");
			this.snapshot = new Snapshot(SessionMode.READ_ONLY, "offline", "EUR", List.of(),
					holdings, watchlist, List.of(), null, null, 0);
		}

		@Override
		public Snapshot snapshot() {
			return this.snapshot;
		}
	}

	private static EarningsProperties settings(boolean watchlist, String threshold,
			boolean portfolioPnl) {
		return new EarningsProperties(true, List.of(LocalTime.of(7, 30)),
				List.of(DayOfWeek.MONDAY), LocalTime.of(23, 45),
				new BigDecimal(threshold), watchlist, portfolioPnl,
				new EarningsProperties.CalendarProperties(Duration.ofDays(90),
						Duration.ofDays(1825), Duration.ofDays(7), Duration.ofHours(24),
						Duration.ofHours(36), Duration.ofDays(45),
						Duration.ofDays(75), Duration.ofDays(120)));
	}

	private static InstrumentSettings properties(
			AgentProperties.InstrumentProperties... instruments) {
		return InstrumentSettings.of(instruments);
	}

	private static Holding holding(String isin, String ticker, String price, String previousClose,
			String cost) {
		return new Holding(isin, "Apple Inc", ticker, new BigDecimal("10"), new BigDecimal(price),
				cost == null ? null : new BigDecimal(cost), "EUR",
				previousClose == null ? null : new BigDecimal(previousClose));
	}

	@Test
	@DisplayName("a holding reporting on the target date becomes a hit")
	void hit() {
		EarningsDigestService digest = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80")),
						List.of()),
				new ScriptedFinance(Map.of("AAPL", MONDAY)), properties(),
				settings(true, "0", true), calendarWith(Map.of("AAPL", MONDAY)));

		EarningsDigestService.Pass pass = digest.run(MONDAY, LocalTime.of(7, 30));

		assertThat(pass.horizon()).isEqualTo("today");
		assertThat(pass.candidates()).isEqualTo(1);
		assertThat(pass.hits()).singleElement().satisfies(hit -> {
			assertThat(hit.ticker()).isEqualTo("AAPL");
			assertThat(hit.held()).isTrue();
			assertThat(hit.changePercent()).isEqualByComparingTo("10");
			assertThat(hit.portfolioPnlPercent()).isEqualByComparingTo("37.5");
		});
	}

	@Test
	@DisplayName("at or after the boundary the pass checks tomorrow, not today")
	void tomorrowBoundary() {
		ScriptedFinance finance = new ScriptedFinance(Map.of("AAPL", MONDAY.plusDays(1)));
		EarningsDigestService digest = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80")),
						List.of()),
				finance, properties(), settings(true, "0", true), calendarOf(finance));

		assertThat(digest.horizonAt(LocalTime.of(23, 44))).isEqualTo("today");
		assertThat(digest.horizonAt(LocalTime.of(23, 45))).isEqualTo("tomorrow");

		EarningsDigestService.Pass pass = digest.run(MONDAY, LocalTime.of(23, 45));

		assertThat(pass.horizon()).isEqualTo("tomorrow");
		assertThat(pass.hits()).singleElement()
				.satisfies(hit -> assertThat(hit.horizon()).isEqualTo("tomorrow"));
	}

	@Test
	@DisplayName("the configured finance symbol wins over the broker ticker")
	void financeSymbolOverride() {
		ScriptedFinance finance = new ScriptedFinance(Map.of("VOD.L", MONDAY));
		EarningsDigestService digest = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("GB1", "VOD", "110", "100", "80")),
						List.of()),
				finance,
				properties(new AgentProperties.InstrumentProperties("GB1", null, "VOD.L", null,
						null, null, null, null)),
				settings(true, "0", true), calendarOf(finance));

		assertThat(digest.run(MONDAY, LocalTime.of(7, 30)).hits()).hasSize(1);
	}

	@Test
	@DisplayName("an instrument with no symbol at all is skipped, never guessed from its name")
	void noSymbol() {
		EarningsDigestService digest = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("IE1", null, "110", "100", "80")), List.of()),
				new ScriptedFinance(Map.of()), properties(), settings(true, "0", true),
				calendarWith(Map.of()));

		EarningsDigestService.Pass pass = digest.run(MONDAY, LocalTime.of(7, 30));

		assertThat(pass.candidates()).isZero();
		assertThat(pass.reason()).contains("no holding or watchlist name maps");
	}

	@Test
	@DisplayName("watchlist names are in scope only when configured, and carry no portfolio figure")
	void watchlistToggle() {
		List<WatchItem> watched = List.of(new WatchItem("US2", "Nvidia Corp", "NVDA",
				new BigDecimal("110"), "USD", false, new BigDecimal("100")));
		ScriptedFinance finance = new ScriptedFinance(Map.of("NVDA", MONDAY));

		EarningsDigestService on = new EarningsDigestService(new ScriptedPortfolio(List.of(), watched), finance,
				properties(), settings(true, "0", true), calendarOf(finance));
		assertThat(on.run(MONDAY, LocalTime.of(7, 30)).hits()).singleElement().satisfies(hit -> {
			assertThat(hit.held()).isFalse();
			assertThat(hit.portfolioPnlPercent()).isNull();
			assertThat(hit.currency()).isEqualTo("USD");
		});

		EarningsDigestService off = new EarningsDigestService(new ScriptedPortfolio(List.of(), watched), finance,
				properties(), settings(false, "0", true), calendarOf(finance));
		assertThat(off.run(MONDAY, LocalTime.of(7, 30)).candidates()).isZero();
	}

	@Test
	@DisplayName("a move below the floor is dropped; an unknown move is not")
	void moveThreshold() {
		Holding small = holding("US1", "AAPL", "101", "100", "80");
		ScriptedFinance finance = new ScriptedFinance(Map.of("AAPL", MONDAY));

		EarningsDigestService.Pass quiet = new EarningsDigestService(new ScriptedPortfolio(List.of(small), List.of()),
				finance, properties(), settings(true, "5", true), calendarOf(finance)).run(MONDAY, LocalTime.of(7, 30));
		assertThat(quiet.hits()).isEmpty();
		assertThat(quiet.small()).as("still a report, so the day is not empty").isEqualTo(1);

		// No previous close, and no quote to fill one in: the move is unknown, which is a
		// different claim from "it barely moved" and must still card.
		Holding unknown = holding("US1", "AAPL", "101", null, "80");
		assertThat(new EarningsDigestService(new ScriptedPortfolio(List.of(unknown), List.of()), finance,
				properties(), settings(true, "5", true), calendarOf(finance)).run(MONDAY, LocalTime.of(7, 30)).hits())
				.hasSize(1);
	}

	@Test
	@DisplayName("a holding with no previous close falls back to one quote lookup")
	void quoteFallback() {
		ScriptedFinance finance = new ScriptedFinance(Map.of("AAPL", MONDAY));
		finance.quotes.put("AAPL", new BigDecimal("100"));

		EarningsDigestService.Pass pass = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", null, "80")),
						List.of()),
				finance, properties(), settings(true, "0", true), calendarOf(finance))
				.run(MONDAY, LocalTime.of(7, 30));

		assertThat(finance.quoted).containsExactly("AAPL");
		assertThat(pass.hits()).singleElement()
				.satisfies(hit -> assertThat(hit.changePercent()).isEqualByComparingTo("10"));
	}

	@Test
	@DisplayName("the snapshot's own move is used, so no quote is fetched for it")
	void snapshotMoveIsPreferred() {
		ScriptedFinance finance = new ScriptedFinance(Map.of("AAPL", MONDAY));

		new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80")),
						List.of()),
				finance, properties(), settings(true, "0", true), calendarOf(finance))
				.run(MONDAY, LocalTime.of(7, 30));

		assertThat(finance.quoted).isEmpty();
	}

	@Test
	@DisplayName("a candidate the store holds no entry for is simply not a hit")
	void missingFromTheStoreIsNotAHit() {
		// A provider refusal is not this pass's problem — the sweep absorbs it and records
		// the symbol in its marker, which EarningsCalendarSweepServiceTest pins. What reaches
		// here is only the consequence: the store has nothing for that name, so it does not card.
		ScriptedFinance finance = new ScriptedFinance(Map.of("NVDA", MONDAY));

		EarningsDigestService.Pass pass = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80"),
						holding("US2", "NVDA", "110", "100", "80")), List.of()),
				finance, properties(), settings(true, "0", true), calendarOf(finance))
				.run(MONDAY, LocalTime.of(7, 30));

		assertThat(pass.candidates()).isEqualTo(2);
		assertThat(pass.hits()).singleElement()
				.satisfies(hit -> assertThat(hit.ticker()).isEqualTo("NVDA"));
	}

	@Test
	@DisplayName("a calendar never swept reports nothing and says why, rather than nothing at all")
	void coldCalendarIsAState() {
		// The key belongs to the sweep, so what this pass tells apart is a calendar with nothing
		// scheduled from one never filled. Reporting "nothing reports today" from the second would
		// be a claim built from no data.
		EarningsCalendarRepository cold = mock(EarningsCalendarRepository.class);
		when(cold.readRefresh()).thenReturn(Optional.empty());

		EarningsDigestService.Pass pass = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80")),
						List.of()),
				new ScriptedFinance(Map.of("AAPL", MONDAY)), properties(),
				settings(true, "0", true), cold).run(MONDAY, LocalTime.of(7, 30));

		assertThat(pass.hits()).isEmpty();
		assertThat(pass.reason()).contains("has not been swept");
		assertThat(pass.horizon()).isEqualTo("today");
	}

	@Test
	@DisplayName("the portfolio figure is withheld when the setting is off")
	void portfolioPnlOptional() {
		EarningsDigestService.Pass pass = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80")),
						List.of()),
				new ScriptedFinance(Map.of("AAPL", MONDAY)), properties(),
				settings(true, "0", false), calendarWith(Map.of("AAPL", MONDAY)))
				.run(MONDAY, LocalTime.of(7, 30));

		assertThat(pass.hits()).singleElement()
				.satisfies(hit -> assertThat(hit.portfolioPnlPercent()).isNull());
	}

	/**
	 * The stored calendar the pass reads, scripted from the same map the provider stub uses.
	 *
	 * <p>Mocked rather than faked: the repository ports have no in-memory implementations any
	 * more, and a hand-rolled one here would be exactly the fake that convention removed.
	 */
	private static EarningsCalendarRepository calendarOf(ScriptedFinance finance) {
		return calendarWith(finance.reporting());
	}

	private static EarningsCalendarRepository calendarWith(Map<String, LocalDate> reporting) {
		EarningsCalendarRepository calendar = mock(EarningsCalendarRepository.class);
		when(calendar.readRefresh()).thenReturn(Optional.of(
				new EarningsCalendarRepository.Refresh(Instant.parse("2026-08-19T06:00:00Z"), 1, 0,
						List.of(), List.of(), null, List.of())));
		when(calendar.inRange(any(), any())).thenAnswer(call -> {
			LocalDate day = call.getArgument(0);
			return reporting.entrySet().stream()
					.filter(scripted -> day.equals(scripted.getValue()))
					.map(scripted -> new EarningsCalendarRepository.Entry(scripted.getKey(),
							"ISIN-" + scripted.getKey(), scripted.getKey(), day,
							new BigDecimal("1.5"), null, Instant.parse("2026-08-19T06:00:00Z")))
					.toList();
		});
		return calendar;
	}

	@Test
	@DisplayName("an instrument that never reports is not a digest candidate either")
	void nonReporterIsNotACandidate() {
		// The sweep excludes funds; this must agree, or a fund is counted as "checked" when
		// nothing ever checks it — the divergence FollowedSymbolsService was extracted to stop.
		ScriptedFinance finance = new ScriptedFinance(Map.of("SCWX.L", MONDAY));

		EarningsDigestService.Pass pass = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("LU1", "SCWX.L", "110", "100", "80")),
						List.of()),
				finance,
				properties(new AgentProperties.InstrumentProperties("LU1", null, "SCWX.L", null,
						null, null, null, false)),
				settings(true, "0", true), calendarOf(finance))
				.run(MONDAY, LocalTime.of(7, 30));

		assertThat(pass.candidates()).isZero();
		assertThat(pass.hits()).isEmpty();
	}

	/** A calendar whose one entry is dated {@code date}, with the actual EPS or none. */
	private static EarningsCalendarRepository calendarDated(LocalDate date, String actual) {
		EarningsCalendarRepository calendar = mock(EarningsCalendarRepository.class);
		when(calendar.readRefresh()).thenReturn(Optional.of(
				new EarningsCalendarRepository.Refresh(Instant.parse("2026-08-19T06:00:00Z"), 1, 0,
						List.of(), List.of(), null, List.of())));
		when(calendar.inRange(any(), any())).thenAnswer(call -> {
			LocalDate from = call.getArgument(0);
			LocalDate to = call.getArgument(1);
			return date.isBefore(from) || date.isAfter(to) ? List.of()
					: List.of(new EarningsCalendarRepository.Entry("AAPL", "ISIN-AAPL", "AAPL", date,
							new BigDecimal("1.5"), actual == null ? null : new BigDecimal(actual),
							Instant.parse("2026-08-19T06:00:00Z")));
		});
		return calendar;
	}

	@Test
	@DisplayName("a name that reported the day before with results out is carded with the day it reported")
	void reportedYesterdayIsCarded() {
		EarningsDigestService digest = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80")),
						List.of()),
				new ScriptedFinance(Map.of()), properties(), settings(true, "0", true),
				calendarDated(MONDAY.minusDays(3), "1.8"));

		// Monday looks back over the weekend to Friday.
		assertThat(digest.reportedSince(MONDAY)).singleElement().satisfies(hit -> {
			assertThat(hit.horizon()).isEqualTo("on Friday");
			assertThat(hit.reported()).isTrue();
			assertThat(hit.epsActual()).isEqualByComparingTo("1.8");
		});
	}

	@Test
	@DisplayName("a date that merely passed, with no actual figure, is not carded as reported")
	void passedWithoutResultsStaysQuiet() {
		EarningsDigestService digest = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80")),
						List.of()),
				new ScriptedFinance(Map.of()), properties(), settings(true, "0", true),
				calendarDated(MONDAY.minusDays(3), null));

		assertThat(digest.reportedSince(MONDAY)).isEmpty();
	}

	@Test
	@DisplayName("a name both held and watched is one card, the holding's")
	void heldAndWatchedIsOneCard() {
		ScriptedFinance finance = new ScriptedFinance(Map.of("AAPL", MONDAY));
		EarningsDigestService digest = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80")),
						List.of(new WatchItem("US1", "Apple", "AAPL", new BigDecimal("110"), "EUR", false,
								new BigDecimal("100")))),
				finance, properties(), settings(true, "0", true), calendarOf(finance));

		EarningsDigestService.Pass pass = digest.run(MONDAY, LocalTime.of(7, 30));

		assertThat(pass.candidates()).isEqualTo(1);
		assertThat(pass.hits()).singleElement().satisfies(hit -> assertThat(hit.held()).isTrue());
	}

	@Test
	@DisplayName("with no portfolio stored yet the pass is unevaluated, never \"no earnings\"")
	void nothingStoredIsUnevaluated() {
		PortfolioService empty = mock(PortfolioService.class);
		when(empty.snapshot()).thenReturn(new PortfolioService.Snapshot(SessionMode.READ_ONLY, "offline", "EUR",
				List.of(), List.of(), List.of(), List.of(PortfolioService.NOTHING_STORED), null, null, 0));
		EarningsDigestService digest = new EarningsDigestService(empty,
				new ScriptedFinance(Map.of("AAPL", MONDAY)), properties(), settings(true, "0", true),
				calendarWith(Map.of("AAPL", MONDAY)));

		assertThat(digest.run(MONDAY, LocalTime.of(7, 30)).evaluated()).isFalse();
	}

	@Test
	@DisplayName("a holding the broker gives no price for is still carded on its report day")
	void anUnpricedHoldingIsCarded() {
		PortfolioService portfolio = mock(PortfolioService.class);
		when(portfolio.snapshot()).thenReturn(new PortfolioService.Snapshot(SessionMode.READ_ONLY, "MONITOR", "EUR", List.of(),
				List.of(), List.of(), List.of("Vodafone (GB1): 3 units held but no price"), null, null, 0, List.of("GB1")));
		ScriptedFinance finance = new ScriptedFinance(Map.of("VOD.L", MONDAY));
		EarningsDigestService digest = new EarningsDigestService(portfolio, finance,
				properties(new AgentProperties.InstrumentProperties("GB1", "Vodafone", "VOD.L", null,
						null, null, null, null)),
				settings(true, "0", true), calendarOf(finance));

		assertThat(digest.run(MONDAY, LocalTime.of(7, 30)).hits()).singleElement().satisfies(hit -> {
			assertThat(hit.held()).isTrue();
			assertThat(hit.name()).isEqualTo("Vodafone");
		});
	}

	@Test
	@DisplayName("a holding without a price is held on its card, whatever else names it")
	void anUnpricedHoldingIsHeld() {
		PortfolioService portfolio = mock(PortfolioService.class);
		when(portfolio.snapshot()).thenReturn(new PortfolioService.Snapshot(SessionMode.READ_ONLY, "MONITOR", "EUR", List.of(),
				List.of(), List.of(new WatchItem("GB1", "Vodafone", "VOD.L", new BigDecimal("110"), "USD", false,
						new BigDecimal("100"))),
				List.of("Vodafone (GB1): 3 units", "Acme (US9): 1 units"), null, null, 0, List.of("GB1", "US9")));
		EarningsCalendarRepository calendar = calendarWith(Map.of());
		when(calendar.inRange(MONDAY, MONDAY)).thenReturn(List.of(
				new EarningsCalendarRepository.Entry("VOD.L", "GB1", "Vodafone", MONDAY, null, null, Instant.EPOCH),
				new EarningsCalendarRepository.Entry("ACME", "US9", "Acme", MONDAY, null, null, Instant.EPOCH)));
		EarningsDigestService digest = new EarningsDigestService(portfolio, new ScriptedFinance(Map.of()), properties(),
				settings(true, "0", true), calendar);

		assertThat(digest.run(MONDAY, LocalTime.of(7, 30)).hits()).hasSize(2).allMatch(hit -> hit.held());
	}
}
