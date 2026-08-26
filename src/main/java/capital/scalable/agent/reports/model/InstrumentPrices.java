package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.portfolio.model.ObservedRange;
import capital.scalable.agent.portfolio.model.PriceAnomaly;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.model.WindowChange;

/**
 * What the price store can say about one instrument, ready for a brief.
 *
 * <p>Every figure here is <em>observed</em> — sampled at the monitor's cadence, not the exchange's
 * print. The template says so; this type keeps the values.
 *
 * @param today the day's own bar, or null when nothing has been recorded yet today
 * @param extremes the observed range per window, by the window's extremes key — every configured
 *     window is present, each either holding a range or naming why it has none
 */
public record InstrumentPrices(
		List<WindowChange> changes,
		PriceBar today,
		Map<String, ObservedRange> extremes) {

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	/** Nothing known — a name the store has not seen, rendered as dashes rather than as zeroes. */
	public static final InstrumentPrices NONE = new InstrumentPrices(List.of(), null, Map.of());

	public InstrumentPrices {
		changes = Objects.isNull(changes) ? List.of() : List.copyOf(changes);
		extremes = Objects.isNull(extremes) ? Map.of() : Map.copyOf(extremes);
	}

	/** One window's answer by its key, or null when this instrument has none at all. */
	public WindowChange change(String key) {
		return this.changes.stream()
				.filter(change -> change.window().key().equals(key))
				.findFirst()
				.orElse(null);
	}

	/** Whether today's move was large enough to be recorded as real rather than a corporate action. */
	public boolean shocked() {
		return Objects.nonNull(this.today) && this.today.anomaly() == PriceAnomaly.PRICE_SHOCK;
	}

	public boolean suspectedSplit() {
		return Objects.nonNull(this.today) && this.today.isSuspectedSplit();
	}

	/** One window's range by its extremes key, or null when this instrument has none at all. */
	public ObservedRange range(String key) {
		return this.extremes.get(key);
	}

	/**
	 * How far below a window's observed high the price sits, as a negative percentage.
	 *
	 * <p>Null when there is no high to measure against. Zero would claim the price is at its high,
	 * which is a statement rather than an absence.
	 */
	public BigDecimal belowHighPercent(String key, BigDecimal price) {
		ObservedRange found = this.extremes.get(key);
		if (Objects.isNull(found) || !found.available() || Objects.isNull(price)
				|| Objects.isNull(found.high()) || found.high().compareTo(BigDecimal.ZERO) <= 0) {
			return null;
		}
		return price.subtract(found.high()).divide(found.high(), Decimals.MATH).multiply(HUNDRED);
	}
}
