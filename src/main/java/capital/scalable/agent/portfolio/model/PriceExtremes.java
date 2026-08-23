package capital.scalable.agent.portfolio.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * The highest and lowest prices observed across a span, with the days they fell on.
 *
 * <p>Observed, not official: these are the extremes of what the monitor saw, so a spike that both
 * began and ended between two cycles is not in here. The dates travel with the figures because
 * "the 52-week high" means little without knowing when it was set.
 */
public record PriceExtremes(
		BigDecimal high,
		LocalDate highOn,
		BigDecimal low,
		LocalDate lowOn) {
}
