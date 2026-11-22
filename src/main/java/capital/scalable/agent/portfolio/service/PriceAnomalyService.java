package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.portfolio.model.PriceAnomaly;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Decides what an overnight gap in a price was.
 *
 * <p>Pure: two prices and the configured thresholds in, a classification out. No repository, no
 * clock, no broker — so the same inputs always reach the same verdict, and the whole of it is
 * testable without a database.
 *
 * <p>Magnitude alone cannot separate the two cases. A 4-for-1 split and a 75% collapse are the same
 * size and demand opposite handling: one puts the series on two scales and must withhold every
 * window crossing it, the other is sound and is the very thing worth reporting.
 *
 * <p>What separates them is the shape of the ratio. A split multiplies the price by an exact whole
 * number or its reciprocal, because that is definitionally what a split is. A market move has no
 * reason to land within a fraction of a percent of 1/4.
 */
@Service
public class PriceAnomalyService {

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	/** Read at each judgement, so a changed tolerance applies to the next price. */
	private final Supplier<PriceProperties> properties;

	@Autowired
	public PriceAnomalyService(LiveSettings settings) {
		this.properties = () -> settings.get(PriceProperties.class);
	}

	/** Fixed values, for a test. */
	public PriceAnomalyService(PriceProperties properties) {
		this.properties = () -> properties;
	}

	/** A classification and the ratio it was reached on, kept together so the row can state both. */
	public record Classification(PriceAnomaly anomaly, BigDecimal ratio) {
	}

	/**
	 * Judges today's price against the previous trading day's close.
	 *
	 * <p>Empty means nothing to say: no comparable previous close, or a move inside the configured
	 * band. Callers pass empty through to the row, where absence is the normal state.
	 *
	 * @param previousClose the close of the preceding <em>trading day</em>, or null when the store
	 *     holds none — a multi-day gap cannot be judged against a single-day threshold, so the
	 *     caller must not substitute an older row here
	 */
	public Optional<Classification> classify(BigDecimal previousClose, BigDecimal price) {
		if (!positive(previousClose) || !positive(price)) {
			return Optional.empty();
		}
		BigDecimal ratio = price.divide(previousClose, Decimals.MATH);
		BigDecimal movePct = ratio.subtract(BigDecimal.ONE).abs().multiply(HUNDRED);
		if (movePct.compareTo(this.properties.get().implausibleMovePct()) <= 0) {
			return Optional.empty();
		}
		return Optional.of(new Classification(
				looksLikeSplit(ratio) ? PriceAnomaly.SUSPECTED_SPLIT : PriceAnomaly.PRICE_SHOCK,
				ratio));
	}

	/**
	 * Whether the ratio is a whole-number split factor, in either direction.
	 *
	 * <p>Expressed as "the factor, or its reciprocal, is near a whole number of at least two" rather
	 * than as a list of known ratios. A list would have to name 2, 3, 4, 5, 7, 10 and 20 — all of
	 * which real companies have used — and would misfile the first one nobody thought of.
	 *
	 * <p>No upper bound is needed: reaching here already required a move past
	 * {@code implausible-move-pct}, and an absurd factor is better read as a suspected split — that
	 * reading withholds figures rather than publishing wrong ones.
	 *
	 * <p>Fractional splits such as 3-for-2 are not recognised. They move the price by a third,
	 * which sits at or under the configured band anyway, so they would rarely arrive here.
	 */
	private boolean looksLikeSplit(BigDecimal ratio) {
		BigDecimal factor = ratio.compareTo(BigDecimal.ONE) >= 0
				? ratio : BigDecimal.ONE.divide(ratio, Decimals.MATH);
		BigDecimal nearestWhole = factor.setScale(0, RoundingMode.HALF_UP);
		if (nearestWhole.compareTo(new BigDecimal("2")) < 0) {
			return false;
		}
		BigDecimal drift = factor.subtract(nearestWhole).abs()
				.divide(nearestWhole, Decimals.MATH);
		return drift.compareTo(this.properties.get().splitRatioTolerance()) <= 0;
	}

	private static boolean positive(BigDecimal value) {
		return Objects.nonNull(value) && value.compareTo(BigDecimal.ZERO) > 0;
	}
}
