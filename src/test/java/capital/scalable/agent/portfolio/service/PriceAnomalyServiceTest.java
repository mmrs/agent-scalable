package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.portfolio.model.PriceAnomaly;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A split and a crash are the same size and demand opposite handling.
 *
 * <p>One means the stored series is on two scales and every window crossing it must be withheld;
 * the other means the series is sound and the move is the thing worth reporting. Only the shape of
 * the ratio separates them.
 */
@DisplayName("an overnight gap is classified by the shape of its ratio")
class PriceAnomalyServiceTest {

	private static final BigDecimal PREVIOUS = new BigDecimal("1000");

	private final PriceAnomalyService service = new PriceAnomalyService(
			new PriceProperties(new BigDecimal("35"), new BigDecimal("0.03"),
				List.of(1, 7), 2, Duration.ZERO, "6m", 2, new BigDecimal("90"), Duration.ofDays(30)));

	private Optional<PriceAnomalyService.Classification> classify(String price) {
		return this.service.classify(PREVIOUS, new BigDecimal(price));
	}

	@Test
	@DisplayName("no previous close means nothing to compare, not a move of zero")
	void withoutAPreviousCloseNothingIsClaimed() {
		assertThat(this.service.classify(null, new BigDecimal("100"))).isEmpty();
		assertThat(this.service.classify(BigDecimal.ZERO, new BigDecimal("100"))).isEmpty();
		assertThat(this.service.classify(PREVIOUS, null)).isEmpty();
	}

	@Test
	@DisplayName("an ordinary day says nothing")
	void anOrdinaryMoveIsNotAnAnomaly() {
		assertThat(classify("1010")).isEmpty();
		assertThat(classify("880")).isEmpty();      // -12%
		assertThat(classify("1340")).isEmpty();     // +34%, just inside the band
	}

	@ParameterizedTest(name = "ratio {0} is a split")
	@DisplayName("whole-number factors are read as corporate actions, in both directions")
	@ValueSource(strings = {
		"500",    // 2-for-1
		"333.4",  // 3-for-1
		"250",    // 4-for-1
		"200",    // 5-for-1
		"142.9",  // 7-for-1, which Apple actually used
		"100",    // 10-for-1
		"50",     // 20-for-1, which Amazon and Alphabet actually used
		"2000",   // 1-for-2 reverse
		"10000"   // 1-for-10 reverse
	})
	void wholeFactorsAreSplits(String price) {
		assertThat(classify(price)).get()
				.extracting(PriceAnomalyService.Classification::anomaly)
				.isEqualTo(PriceAnomaly.SUSPECTED_SPLIT);
	}

	@Test
	@DisplayName("a split carries the day's own drift and is still recognised")
	void aSplitPlusOrdinaryTradingIsStillASplit() {
		// A 2-for-1 does not land on exactly half: the stock trades that day too.
		assertThat(classify("505")).get()
				.extracting(PriceAnomalyService.Classification::anomaly)
				.isEqualTo(PriceAnomaly.SUSPECTED_SPLIT);
		assertThat(classify("494")).get()
				.extracting(PriceAnomalyService.Classification::anomaly)
				.isEqualTo(PriceAnomaly.SUSPECTED_SPLIT);
	}

	@Test
	@DisplayName("a large move that lands nowhere near a whole factor is read as real")
	void anArbitraryCollapseIsAShock() {
		// -73%, close in magnitude to a 4-for-1 but not on its ratio.
		assertThat(classify("270")).get()
				.extracting(PriceAnomalyService.Classification::anomaly)
				.isEqualTo(PriceAnomaly.PRICE_SHOCK);
		assertThat(classify("600")).get()   // -40%
				.extracting(PriceAnomalyService.Classification::anomaly)
				.isEqualTo(PriceAnomaly.PRICE_SHOCK);
		assertThat(classify("1600")).get()  // +60%
				.extracting(PriceAnomalyService.Classification::anomaly)
				.isEqualTo(PriceAnomaly.PRICE_SHOCK);
	}

	@Test
	@DisplayName("an exact 4-for-1 ratio is read as a split, deliberately, even if it was a crash")
	void anExactSplitRatioIsReadAsASplit() {
		// A 75% fall and a 4-for-1 split produce the identical ratio. Nothing can tell them apart
		// from prices alone, so the tie goes to the split: that withholds figures and says why,
		// where the other reading publishes a -75% year that may never have happened.
		assertThat(classify("250")).get()
				.extracting(PriceAnomalyService.Classification::anomaly)
				.isEqualTo(PriceAnomaly.SUSPECTED_SPLIT);
	}

	@Test
	@DisplayName("the ratio it decided on travels with the classification")
	void theRatioIsRecorded() {
		assertThat(classify("100")).get()
				.extracting(PriceAnomalyService.Classification::ratio)
				.satisfies(ratio -> assertThat(new BigDecimal("0.1"))
						.isEqualByComparingTo((BigDecimal) ratio));
	}

	@Test
	@DisplayName("the same inputs always reach the same verdict")
	void classificationIsDeterministic() {
		for (int run = 0; run < 50; run++) {
			assertThat(classify("100")).get()
					.extracting(PriceAnomalyService.Classification::anomaly)
					.isEqualTo(PriceAnomaly.SUSPECTED_SPLIT);
			assertThat(classify("270")).get()
					.extracting(PriceAnomalyService.Classification::anomaly)
					.isEqualTo(PriceAnomaly.PRICE_SHOCK);
		}
	}

	@Test
	@DisplayName("a tighter tolerance narrows what counts as a split, from configuration alone")
	void toleranceComesFromConfiguration() {
		PriceAnomalyService strict = new PriceAnomalyService(
				new PriceProperties(new BigDecimal("35"), new BigDecimal("0.001"),
				List.of(1, 7), 2, Duration.ZERO, "6m", 2, new BigDecimal("90"), Duration.ofDays(30)));

		assertThat(strict.classify(PREVIOUS, new BigDecimal("505"))).get()
				.extracting(PriceAnomalyService.Classification::anomaly)
				.isEqualTo(PriceAnomaly.PRICE_SHOCK);
		assertThat(strict.classify(PREVIOUS, new BigDecimal("500"))).get()
				.extracting(PriceAnomalyService.Classification::anomaly)
				.isEqualTo(PriceAnomaly.SUSPECTED_SPLIT);
	}
}
