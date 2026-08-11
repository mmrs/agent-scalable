package capital.scalable.agent.config;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The scheduled earnings digest — who reports today, pushed rather than asked for.
 *
 * <p>Restored from the retired system, which sent this and whose replacement only answered on
 * request. The difference matters more than it looks: a digest you have to ask for is one you ask
 * for after you already knew, which is the opposite of a heads-up.
 */
@Validated
@ConfigurationProperties(prefix = "agent.earnings")
public record EarningsProperties(

		@NotNull(message = "agent.earnings.enabled is required")
		Boolean enabled,

		/**
		 * When the digest fires, in the market's zone.
		 *
		 * <p>Three by default and each answers a different question: a morning heads-up, one before
		 * the US open, one after the US close when results are actually out. The same instrument
		 * can card twice in a day — pending in the morning, reported at night — and that is the
		 * point rather than a duplicate.
		 */
		@NotEmpty(message = "agent.earnings.times is required")
		List<LocalTime> times,

		/**
		 * Which days it runs. Companies report on trading days, so a slot landing on a weekend
		 * never fires at all rather than firing and finding nothing.
		 */
		@NotEmpty(message = "agent.earnings.days is required")
		List<DayOfWeek> days,

		/**
		 * At or after this time, a run checks <b>tomorrow</b> instead of today.
		 *
		 * <p>Decided by the wall clock rather than by which slot fired, so the boundary stays
		 * correct when the times above are edited. It sits after every configured time, so the
		 * default three runs all evaluate today.
		 */
		@NotNull(message = "agent.earnings.tomorrow-from is required")
		LocalTime tomorrowFrom,

		/**
		 * How often the schedule checks whether a slot is due.
		 *
		 * <p>A list of times is not expressible as a {@code @Scheduled} expression, so the times
		 * above are matched by a tick. Anything coarser than a minute would miss them.
		 */
		@NotNull(message = "agent.earnings.tick is required")
		Duration tick,

		/** Only card a last-day move whose magnitude reaches this. Zero cards every reporter. */
		@NotNull(message = "agent.earnings.move-alert-pct is required")
		BigDecimal moveAlertPct,

		/** Include watchlist names, not only held ones. */
		@NotNull(message = "agent.earnings.watchlist is required")
		Boolean watchlist,

		/**
		 * Append the holding's unrealized percentage to the card.
		 *
		 * <p>Held candidates only. A watchlist name has no cost basis, so there is no percentage
		 * to append and none is invented.
		 */
		@NotNull(message = "agent.earnings.include-portfolio-pnl is required")
		Boolean includePortfolioPnl) {

	public boolean isEnabled() {
		return Boolean.TRUE.equals(this.enabled);
	}

	public boolean includesWatchlist() {
		return Boolean.TRUE.equals(this.watchlist);
	}

	public boolean includesPortfolioPnl() {
		return Boolean.TRUE.equals(this.includePortfolioPnl);
	}
}
