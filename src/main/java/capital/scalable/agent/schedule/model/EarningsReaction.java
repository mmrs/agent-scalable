package capital.scalable.agent.schedule.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One reaction window that closed at the last session, as the digest's morning block names it.
 *
 * @param percent null when the window could not be measured, with {@code reason} saying why
 */
public record EarningsReaction(String name, String ticker, boolean held, LocalDate reportedOn,
		int days, BigDecimal percent, String reason) {
}
