package capital.scalable.agent.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.portfolio.model.PriceWindow;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the brief offers is what may be selected by default.
 *
 * <p>Counting the configured list instead is one short: year-to-date is offered after the day
 * spans, so no configuration could open the brief with it showing. Counting the raw list would
 * also let a repeated entry reach the cap by accident.
 */
@DisplayName("the default column cap counts what is actually offered")
class PricePropertiesTest {

	private static PriceProperties with(List<Integer> windows, int defaults) {
		return new PriceProperties(new BigDecimal("35"), new BigDecimal("0.03"),
				windows, defaults, Duration.ZERO, "6m", 2, new BigDecimal("90"), Duration.ofDays(30));
	}

	@Test
	@DisplayName("the offered columns are the distinct spans plus year-to-date")
	void offeredCountsTheSpansAndYearToDate() {
		assertThat(with(List.of(1, 7, 30), 2).offeredColumns()).isEqualTo(4);
		assertThat(PriceWindow.from(List.of(1, 7, 30)))
				.as("and that is exactly what the brief renders")
				.hasSize(4);
	}

	@Test
	@DisplayName("year-to-date can be a default column, which it could not before")
	void yearToDateCanStartVisible() {
		PriceProperties properties = with(List.of(1, 7, 30), 4);

		assertThat(properties.isDefaultWithinTheWindows()).isTrue();
		assertThat(PriceWindow.from(properties.changeWindows()).get(3).key())
				.as("the fourth column is the one the old cap could never reach")
				.isEqualTo("YTD");
	}

	@Test
	@DisplayName("a duplicate span counts once, so a typo cannot reach year-to-date")
	void duplicatesCollapse() {
		// [1, 1, 7] renders D1, D7 and YTD. Counting the raw list let a cap of 3 pass and then
		// select YTD — the one arrangement no correct configuration produces.
		PriceProperties properties = with(List.of(1, 1, 7), 3);

		assertThat(properties.offeredColumns()).isEqualTo(3);
		assertThat(properties.isDefaultWithinTheWindows()).isTrue();
		assertThat(PriceWindow.from(properties.changeWindows())).hasSize(3);
	}

	@Test
	@DisplayName("asking for more columns than exist is refused at startup")
	void tooManyDefaultsIsRefused() {
		assertThat(with(List.of(1, 7), 4).isDefaultWithinTheWindows())
				.as("two spans plus YTD is three columns; four is a typo")
				.isFalse();
	}

	@Test
	@DisplayName("no windows at all still counts year-to-date")
	void nullWindowsStillOfferYearToDate() {
		assertThat(with(null, 1).offeredColumns()).isEqualTo(1);
		assertThat(with(null, 1).isDefaultWithinTheWindows())
				.as("validation must not decide anything while another rule reports the real fault")
				.isTrue();
	}
}
