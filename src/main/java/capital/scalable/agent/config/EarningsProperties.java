package capital.scalable.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The scheduled earnings digest — who reports today, pushed rather than asked for.
 *
 * <p>The difference from an on-request answer matters more than it looks: a digest you have to
 * ask for is one you ask for after you already knew, which is the opposite of a heads-up.
 */
@Validated
@ConfigurationProperties(prefix = "agent.earnings")
public record EarningsProperties(

		@NotNull(message = "agent.earnings.enabled is required")
		Boolean enabled,

		/**
		 * When the digest fires, in the market's zone.
		 *
		 * <p>Three by default, each answering a different question: a morning heads-up, one before the US
		 * open, one after the US close when results are actually out. The same instrument can card twice in
		 * a day — pending in the morning, reported at night — and that is the point, not a duplicate.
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
		Boolean includePortfolioPnl,

		/** The locally held calendar both the digest and the tool read from. */
		@NotNull(message = "agent.earnings.calendar is required")
		@Valid
		CalendarProperties calendar) implements Supplier<EarningsProperties> {

	/** A record is its own fixed supplier: a test passes one where a reader takes live settings. */
	@Override
	public EarningsProperties get() {
		return this;
	}


	/**
	 * The bounds of the stored calendar, and how often it is refreshed.
	 *
	 * <p>Widening {@code horizon} or {@code retention} costs rows and nothing else: the provider
	 * returns a symbol's whole range in one call, so the request count is the number of followed
	 * symbols whatever the range asked for.
	 *
	 * <p>{@code retention} and {@code settleBack} both reach backwards but answer different
	 * questions: how long an entry is kept, against how long it keeps being re-asked about.
	 *
	 * <p>Collapsing them breaks one or the other — fetching over retention re-requests a year of
	 * settled history every sweep, and retaining only settle-back discards the record a week after
	 * it became worth having.
	 */
	public record CalendarProperties(

			/** How far ahead the sweep fetches and the store answers for. */
			@NotNull(message = "agent.earnings.calendar.horizon is required")
			Duration horizon,

			/**
			 * How long an entry is kept once its date has passed.
			 *
			 * <p>This is the whole source of "when did X last report": the provider drops past
			 * entries, so the record is what was accumulated while the date was still ahead.
			 */
			@NotNull(message = "agent.earnings.calendar.retention is required")
			Duration retention,

			/**
			 * How far behind today the sweep keeps asking, so a pending entry can become reported.
			 *
			 * <p>An actual EPS is published after the reporting date, never with it.
			 */
			@NotNull(message = "agent.earnings.calendar.settle-back is required")
			Duration settleBack,

			/** How much time must have passed since the last full sweep before another is owed. */
			@NotNull(message = "agent.earnings.calendar.sweep is required")
			Duration sweep,

			/** How often the schedule asks whether a sweep is owed. */
			@NotNull(message = "agent.earnings.calendar.tick is required")
			Duration tick,

			/** Past this since the last full sweep, answers are marked stale rather than current. */
			@NotNull(message = "agent.earnings.calendar.stale-after is required")
			Duration staleAfter,

			/**
			 * How far a passed, unconfirmed date may sit before a returned future date and still be
			 * read as that report moved. Shorter than a quarter, so two reports cannot fall inside it.
			 */
			@NotNull(message = "agent.earnings.calendar.moved-within is required")
			Duration movedWithin,

			/**
			 * The longest a report may follow the end of the quarter it covers. Shorter than a
			 * quarter, so one quarter at most can fill a passed entry's missing actual.
			 */
			@NotNull(message = "agent.earnings.calendar.report-lag is required")
			Duration reportLag,

			/** How far back a passed entry with no actual keeps its quarters being asked for. */
			@NotNull(message = "agent.earnings.calendar.backfill-within is required")
			Duration backfillWithin) {

		@AssertTrue(message = "agent.earnings.calendar.horizon, .retention, .settle-back, .sweep, "
				+ ".tick, .stale-after, .moved-within, .report-lag and .backfill-within must all be "
				+ "positive — a zero window is not a default")
		public boolean isEveryWindowPositive() {
			return positive(this.horizon) && positive(this.retention) && positive(this.settleBack)
					&& positive(this.sweep) && positive(this.tick) && positive(this.staleAfter)
					&& positive(this.movedWithin) && positive(this.reportLag)
					&& positive(this.backfillWithin);
		}

		@AssertTrue(message = "agent.earnings.calendar.tick must not exceed .sweep — a coarser "
				+ "tick rounds the sweep's timing up to itself")
		public boolean isTickWithinSweep() {
			return Objects.isNull(this.tick) || Objects.isNull(this.sweep)
					|| this.tick.compareTo(this.sweep) <= 0;
		}

		@AssertTrue(message = "agent.earnings.calendar.settle-back must be shorter than "
				+ ".retention — otherwise the sweep re-fetches rows pruning has already removed, "
				+ "churning them in and out")
		public boolean isSettleBackWithinRetention() {
			return anyNull() || this.settleBack.compareTo(this.retention) < 0;
		}

		@AssertTrue(message = "agent.earnings.calendar.stale-after must exceed .sweep — "
				+ "otherwise every answer reads stale in the hours before the next sweep")
		public boolean isStaleAfterBeyondSweep() {
			return anyNull() || this.staleAfter.compareTo(this.sweep) > 0;
		}

		/** Days of horizon, as {@link java.time.LocalDate} arithmetic needs them. */
		public long horizonDays() {
			return this.horizon.toDays();
		}

		/** Days of settle-back, as {@link java.time.LocalDate} arithmetic needs them. */
		public long settleBackDays() {
			return this.settleBack.toDays();
		}

		/** Days of moved-within, as {@link java.time.LocalDate} arithmetic needs them. */
		public long movedWithinDays() {
			return this.movedWithin.toDays();
		}

		/** Days of report-lag, as {@link java.time.LocalDate} arithmetic needs them. */
		public long reportLagDays() {
			return this.reportLag.toDays();
		}

		/** Days of backfill-within, as {@link java.time.LocalDate} arithmetic needs them. */
		public long backfillWithinDays() {
			return this.backfillWithin.toDays();
		}

		/** Days of retention, as {@link java.time.LocalDate} arithmetic needs them. */
		public long retentionDays() {
			return this.retention.toDays();
		}

		/** Null is left to the {@code @NotNull} messages above rather than reported twice. */
		private boolean anyNull() {
			return Objects.isNull(this.horizon) || Objects.isNull(this.retention)
					|| Objects.isNull(this.settleBack) || Objects.isNull(this.sweep)
					|| Objects.isNull(this.tick) || Objects.isNull(this.staleAfter);
		}

		private static boolean positive(Duration value) {
			return Objects.isNull(value) || (!value.isZero() && !value.isNegative());
		}
	}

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
