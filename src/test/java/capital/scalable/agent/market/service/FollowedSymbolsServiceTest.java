package capital.scalable.agent.market.service;

import capital.scalable.agent.config.AgentProperties;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.market.service.FollowedSymbolsService.Followed;
import capital.scalable.agent.portfolio.service.PortfolioService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("the followed set")
class FollowedSymbolsServiceTest {

	private static final FollowedSymbolsService FOLLOWED =
			new FollowedSymbolsService(null, InstrumentSettings.of(), settings());

	private static Holding holding(String isin, String ticker) {
		return new Holding(isin, ticker + " Inc", ticker, BigDecimal.ONE, BigDecimal.TEN,
				BigDecimal.ONE, "EUR");
	}

	private static WatchItem watched(String isin, String ticker) {
		return new WatchItem(isin, ticker + " Inc", ticker, BigDecimal.TEN, "EUR", false);
	}

	private static PortfolioService.Snapshot snapshot(List<Holding> holdings,
			List<WatchItem> watchlist) {
		return new PortfolioService.Snapshot(SessionMode.READ_ONLY, "SUGGEST", "EUR", List.of(),
				holdings, watchlist, List.of(), null, null, 0);
	}

	@Test
	@DisplayName("each followed name says whether it was held, and held wins over watched")
	void heldIsFlagged() {
		PortfolioService.Snapshot read = snapshot(
				List.of(holding("US1", "AAPL"), holding("US2", "NVDA")),
				List.of(watched("US3", "ASML"), watched("US1", "AAPL")));

		assertThat(FOLLOWED.resolveIn(read).followed())
				.extracting(Followed::symbol, Followed::held)
				.containsExactly(
						tuple("AAPL", true),
						tuple("NVDA", true),
						tuple("ASML", false));
	}

	private static EarningsProperties settings() {
		return new EarningsProperties(true, List.of(), List.of(), null,
				BigDecimal.ZERO, true, true,
				new EarningsProperties.CalendarProperties(Duration.ofDays(90),
						Duration.ofDays(1825), Duration.ofDays(7), Duration.ofHours(24),
						Duration.ofHours(36), Duration.ofDays(45),
						Duration.ofDays(75), Duration.ofDays(120)));
	}

	@Test
	@DisplayName("a name without a price is still followed, so its stored dates are not dropped")
	void unpricedIsNotUnfollowed() {
		assertThat(FOLLOWED.resolveIn(new PortfolioService.Snapshot(SessionMode.READ_ONLY, "SUGGEST", "EUR", List.of(),
				List.of(), List.of(), List.of(), null, null, 0, List.of("US2"))).unpriced()).containsExactly("US2");
	}

	@Test
	@DisplayName("a holding or watched name without a price is swept under the symbol the instrument table gives it")
	void unpricedIsStillSwept() {
		InstrumentSettings table = mock(InstrumentSettings.class);
		AgentProperties.InstrumentProperties row = mock(AgentProperties.InstrumentProperties.class);
		when(row.isReportingEarnings()).thenReturn(true);
		when(row.symbolOr(null)).thenReturn("NVDA");
		when(table.forIsin("US67066G1040")).thenReturn(row);
		AgentProperties.InstrumentProperties other = mock(AgentProperties.InstrumentProperties.class);
		when(other.isReportingEarnings()).thenReturn(true);
		when(other.symbolOr(null)).thenReturn("ASML");
		when(table.forIsin("NL0010273215")).thenReturn(other);

		assertThat(new FollowedSymbolsService(null, table, FollowedSymbolsServiceTest::settings)
				.resolveIn(new PortfolioService.Snapshot(SessionMode.READ_ONLY, "SUGGEST", "EUR", List.of(), List.of(),
						List.of(), List.of("NVIDIA (US67066G1040): no price"), null, null, 0, List.of("US67066G1040", "NL0010273215")))
				.followed()).extracting(Followed::symbol, Followed::held)
				.containsExactly(tuple("NVDA", true), tuple("ASML", false));
	}
}
