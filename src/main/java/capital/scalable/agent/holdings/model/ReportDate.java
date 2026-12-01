package capital.scalable.agent.holdings.model;

import java.math.BigDecimal;
import java.time.LocalDate;

import capital.scalable.agent.market.model.ReportTime;

/**
 * One fiscal report date as the stored calendar holds it.
 *
 * @param reported true only when an actual figure is stored; a date that has passed without one is
 *     not called reported
 */
public record ReportDate(LocalDate date, ReportTime time, BigDecimal epsEstimate, BigDecimal epsActual,
		String epsCurrency, boolean reported) {
}
