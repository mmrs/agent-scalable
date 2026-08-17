package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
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
import capital.scalable.agent.market.exception.MarketDataException;
import capital.scalable.agent.portfolio.service.PortfolioService;

import static org.assertj.core.api.Assertions.assertThat;

/** What one digest pass looks at, and what it decides to say about it. */
class EarningsDigestServiceTest {

	private static final LocalDate MONDAY = LocalDate.of(2026, 8, 10);

	/** Returns a calendar entry only for the symbols and dates the test named. */
	private static final class ScriptedFinance extends FinanceClient {

		private final Map<String, LocalDate> reporting;

		private final Map<String, BigDecimal> quotes = new HashMap<>();

		private final List<String> quoted = new ArrayList<>();

		private boolean available = true;

		private String failing;

		ScriptedFinance(Map<String, LocalDate> reporting) {
			super("a-key", Duration.ofSeconds(1));
			this.reporting = reporting;
		}

		@Override
		public boolean isAvailable() {
			return this.available;
		}

		@Override
		public Optional<Earnings> earnings(String symbol, LocalDate date) {
			if (symbol.equals(this.failing)) {
				throw new MarketDataException("scripted failure");
			}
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
			super(null, null, null, null, null, null, "EUR");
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
				List.of(DayOfWeek.MONDAY), LocalTime.of(23, 45), Duration.ofMinutes(1),
				new BigDecimal(threshold), watchlist, portfolioPnl);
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
				settings(true, "0", true));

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
				finance, properties(), settings(true, "0", true));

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
						null, null, null)),
				settings(true, "0", true));

		assertThat(digest.run(MONDAY, LocalTime.of(7, 30)).hits()).hasSize(1);
	}

	@Test
	@DisplayName("an instrument with no symbol at all is skipped, never guessed from its name")
	void noSymbol() {
		EarningsDigestService digest = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("IE1", null, "110", "100", "80")), List.of()),
				new ScriptedFinance(Map.of()), properties(), settings(true, "0", true));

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
				properties(), settings(true, "0", true));
		assertThat(on.run(MONDAY, LocalTime.of(7, 30)).hits()).singleElement().satisfies(hit -> {
			assertThat(hit.held()).isFalse();
			assertThat(hit.portfolioPnlPercent()).isNull();
			assertThat(hit.currency()).isEqualTo("USD");
		});

		EarningsDigestService off = new EarningsDigestService(new ScriptedPortfolio(List.of(), watched), finance,
				properties(), settings(false, "0", true));
		assertThat(off.run(MONDAY, LocalTime.of(7, 30)).candidates()).isZero();
	}

	@Test
	@DisplayName("a move below the floor is dropped; an unknown move is not")
	void moveThreshold() {
		Holding small = holding("US1", "AAPL", "101", "100", "80");
		ScriptedFinance finance = new ScriptedFinance(Map.of("AAPL", MONDAY));

		assertThat(new EarningsDigestService(new ScriptedPortfolio(List.of(small), List.of()), finance,
				properties(), settings(true, "5", true)).run(MONDAY, LocalTime.of(7, 30)).hits())
				.isEmpty();

		// No previous close, and no quote to fill one in: the move is unknown, which is a
		// different claim from "it barely moved" and must still card.
		Holding unknown = holding("US1", "AAPL", "101", null, "80");
		assertThat(new EarningsDigestService(new ScriptedPortfolio(List.of(unknown), List.of()), finance,
				properties(), settings(true, "5", true)).run(MONDAY, LocalTime.of(7, 30)).hits())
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
				finance, properties(), settings(true, "0", true))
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
				finance, properties(), settings(true, "0", true)).run(MONDAY, LocalTime.of(7, 30));

		assertThat(finance.quoted).isEmpty();
	}

	@Test
	@DisplayName("one failing lookup loses that instrument, not the pass")
	void oneFailureIsContained() {
		ScriptedFinance finance = new ScriptedFinance(Map.of("AAPL", MONDAY, "NVDA", MONDAY));
		finance.failing = "AAPL";

		EarningsDigestService.Pass pass = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80"),
						holding("US2", "NVDA", "110", "100", "80")), List.of()),
				finance, properties(), settings(true, "0", true))
				.run(MONDAY, LocalTime.of(7, 30));

		assertThat(pass.candidates()).isEqualTo(2);
		assertThat(pass.hits()).singleElement()
				.satisfies(hit -> assertThat(hit.ticker()).isEqualTo("NVDA"));
	}

	@Test
	@DisplayName("no API key is a state, not a failure — it reports nothing and says why")
	void unavailable() {
		ScriptedFinance finance = new ScriptedFinance(Map.of("AAPL", MONDAY));
		finance.available = false;

		EarningsDigestService.Pass pass = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80")),
						List.of()),
				finance, properties(), settings(true, "0", true))
				.run(MONDAY, LocalTime.of(7, 30));

		assertThat(pass.hits()).isEmpty();
		assertThat(pass.reason()).contains("no market-data API key");
		assertThat(pass.horizon()).isEqualTo("today");
	}

	@Test
	@DisplayName("the portfolio figure is withheld when the setting is off")
	void portfolioPnlOptional() {
		EarningsDigestService.Pass pass = new EarningsDigestService(
				new ScriptedPortfolio(List.of(holding("US1", "AAPL", "110", "100", "80")),
						List.of()),
				new ScriptedFinance(Map.of("AAPL", MONDAY)), properties(),
				settings(true, "0", false)).run(MONDAY, LocalTime.of(7, 30));

		assertThat(pass.hits()).singleElement()
				.satisfies(hit -> assertThat(hit.portfolioPnlPercent()).isNull());
	}
}
