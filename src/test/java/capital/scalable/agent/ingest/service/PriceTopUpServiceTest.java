package capital.scalable.agent.ingest.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.config.repository.InstrumentRepository;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * The configured timeframe is checked at startup, not discovered by nothing happening.
 */
@DisplayName("the top-up refuses a timeframe it cannot measure")
class PriceTopUpServiceTest {

	private static PriceProperties with(String timeframe) {
		return new PriceProperties(new BigDecimal("35"), new BigDecimal("0.03"),
				List.of(1, 7), 2, Duration.ZERO, timeframe, 5, new BigDecimal("90"), Duration.ofDays(30));
	}

	private static PriceTopUpService build(String timeframe) {
		return new PriceTopUpService(mock(PriceBackfillService.class),
				mock(InstrumentRepository.class), with(timeframe), "EUR");
	}

	@Test
	@DisplayName("a timeframe outside the daily set ends the launch, naming what is valid")
	void anUnmeasurableTimeframeFailsTheLaunch() {
		// 1y is every third day. Left unchecked it maps to no span at all, which makes every
		// window zero days wide and every instrument look covered — backfill would stop with
		// no error and no log line.
		assertThatThrownBy(() -> build("1y"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("agent.prices.backfill-timeframe")
				.hasMessageContaining("1y")
				.hasMessageContaining("6m");
	}

	@Test
	@DisplayName("the daily timeframes are accepted, whatever their casing or padding")
	void theDailyTimeframesAreAccepted() {
		assertThatCode(() -> build("6m")).doesNotThrowAnyException();
		assertThatCode(() -> build("3m")).doesNotThrowAnyException();
		assertThatCode(() -> build(" 6M ")).doesNotThrowAnyException();
	}
}
