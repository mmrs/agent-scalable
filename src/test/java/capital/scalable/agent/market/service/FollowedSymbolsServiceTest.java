package capital.scalable.agent.market.service;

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
		return new EarningsProperties(true, List.of(), List.of(), null, Duration.ofMinutes(1),
				BigDecimal.ZERO, true, true,
				new EarningsProperties.CalendarProperties(Duration.ofDays(90),
						Duration.ofDays(1825), Duration.ofDays(7), Duration.ofHours(24),
						Duration.ofHours(1), Duration.ofHours(36), Duration.ofDays(45),
						Duration.ofDays(75), Duration.ofDays(120)));
	}
}
