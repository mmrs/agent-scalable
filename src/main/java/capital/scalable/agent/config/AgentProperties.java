package capital.scalable.agent.config;

import java.time.temporal.ChronoUnit;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.annotation.Scheduled;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

import org.springframework.util.StringUtils;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import java.time.format.DateTimeFormatter;
import java.time.LocalDate;
import java.time.DateTimeException;

/**
 * Every tunable the agent has, bound in one place.
 *
 * <p>The rule this type exists to keep: no threshold, window or cooldown is defined in code.
 * Validation is what enforces it — a missing value fails the context at startup and names the
 * property, which is stricter than Spring's relaxed binding would be on its own.
 *
 * <p>The complementary half of the rule — that no literal creeps back into a service — is an
 * architecture test, since no amount of validation here can catch a number written inline
 * somewhere else.
 */
@Validated
@ConfigurationProperties(prefix = "agent")
public record AgentProperties(

		@Valid @NotNull(message = "agent.verdict is required")
		VerdictProperties verdict,

		@Valid @NotNull(message = "agent.monitor is required")
		MonitorProperties monitor,

		@Valid @NotNull(message = "agent.ingest is required")
		IngestProperties ingest,

		@Valid @NotNull(message = "agent.market-hours is required")
		MarketHoursProperties marketHours,

		@Valid @NotNull(message = "agent.schedule is required")
		ScheduleProperties schedule,

		@Valid @NotNull(message = "agent.watch is required")
		WatchProperties watch,

		@Valid @NotNull(message = "agent.reports is required")
		ReportProperties reports,

		@Valid @NotNull(message = "agent.usage is required")
		UsageProperties usage) implements Supplier<AgentProperties> {

	/** A record is its own fixed supplier: a test passes one where a reader takes live settings. */
	@Override
	public AgentProperties get() {
		return this;
	}


	/** How often each broker dataset is read; the snapshot's gap is what the market-hours math reads. */
	public record IngestProperties(

			@Valid @NotNull(message = "agent.ingest.snapshot is required")
			Cadence snapshot,

			@Valid @NotNull(message = "agent.ingest.transactions is required")
			Cadence transactions,

			@Valid @NotNull(message = "agent.ingest.session is required")
			Cadence session) {

		/** A dataset with the cron it is read on; {@code "-"} stops it. */
		public record Cadence(@NotBlank(message = "an agent.ingest.*.cron is required") String cron) {

			/** Refused here, on save and at start: one that does not parse would stop the reads in silence. */
			public Cadence {
				if (StringUtils.hasText(cron) && !Scheduled.CRON_DISABLED.equals(cron)
						&& !CronExpression.isValidExpression(cron)) {
					throw new IllegalArgumentException("agent.ingest.*.cron = \"" + cron + "\" is not a valid "
							+ "cron expression (six fields, seconds first), nor \"-\" to stop the reads");
				}
			}

			public boolean isOn() {
				return !interval().isZero();
			}

			/** The gap between two reads; zero when the cron is switched off. */
			public Duration interval() {
				return CronCadence.of(this.cron);
			}
		}

		/** A test's ingest with the same cron for every dataset. */
		public static IngestProperties every(String cron) {
			return new IngestProperties(new Cadence(cron), new Cadence(cron), new Cadence(cron));
		}
	}

	/** The monitor's rate-limit pause; when it runs is {@code agent.ingest.snapshot}. */
	public record MonitorProperties(

			/**
			 * How long to stop cycling once the broker has refused for rate limiting.
			 *
			 * <p>Its own window rather than the interval's: the interval is how often to look when
			 * looking is allowed, and this is how long to stop when it is not.
			 */
			@NotNull(message = "agent.monitor.rate-limit-cool-off is required")
			Duration rateLimitCoolOff) {
	}

	/**
	 * How long the usage journal is kept.
	 *
	 * <p>Its own window rather than the monitor's: usage events are written per outbound call —
	 * thousands a day at a one-minute interval — and are the only collection here that grows without
	 * bound, so the window that governs them is the one that decides how large the database gets.
	 */
	public record UsageProperties(
			@NotNull(message = "agent.usage.retention is required")
			Duration retention) {
	}

	/**
	 * The band a watchlist name must cross before it is worth mentioning.
	 *
	 * <p>Separate from the verdict thresholds because a watched name has no cost basis: the only
	 * thing that can be said about it is that it moved.
	 */
	public record WatchProperties(
			@NotNull(message = "agent.watch.enabled is required") Boolean enabled,

			@NotEmpty(message = "agent.watch.up is required and must not be empty — gates are never defaulted in code")
			List<@NotNull @Positive(message = "every agent.watch.up rung must be positive") BigDecimal> up,

			@NotEmpty(message = "agent.watch.down is required and must not be empty — gates are never defaulted in code")
			List<@NotNull @Positive(message = "every agent.watch.down rung must be positive") BigDecimal> down,

			/** A run ends when the price gives back this percent of its travel. */
			@NotNull(message = "agent.watch.run-reset-retrace-pct is required — the retrace is never defaulted in code")
			@Positive(message = "agent.watch.run-reset-retrace-pct must be positive")
			BigDecimal runResetRetracePct) {

		public boolean isEnabled() {
			return Boolean.TRUE.equals(this.enabled);
		}
	}

	/**
	 * One instrument's settings, as the engine consumes them.
	 *
	 * <p>Not bound from configuration: the table lives in the {@code instruments} collection and is
	 * served by {@code InstrumentTableService}. This stays here as the shape, because the thresholds
	 * it overrides are {@link VerdictProperties}.
	 *
	 * @param financeSymbol the symbol the market-data API knows this by, when the broker's ticker
	 *     is absent or different. The shipped table carries 78 of these, so ignoring them means
	 *     reporting no earnings at all while appearing to work.
	 * @param muted the holding still receives a verdict; it simply never alerts
	 */
	public record InstrumentProperties(
			String isin,
			String name,
			String financeSymbol,
			Boolean muted,
			String note,
			BigDecimal verdictSellProfitPct,
			BigDecimal verdictBuyDipPct,

			/** False only for an instrument that never reports — an ETF, typically. */
			Boolean reportsEarnings) {

		/** Public because the merged table in config.repository returns it for an unknown ISIN. */
		public static InstrumentProperties none(String isin) {
			return new InstrumentProperties(isin, null, null, null, null, null, null, null);
		}

		/**
		 * Whether the earnings sweep should ask about this instrument at all.
		 *
		 * <p>True unless explicitly set false, so an instrument nobody has classified is swept —
		 * a missing flag must never be the reason a real reporter goes uncovered.
		 */
		public boolean isReportingEarnings() {
			return !Boolean.FALSE.equals(this.reportsEarnings);
		}

		public boolean isMuted() {
			return Boolean.TRUE.equals(this.muted);
		}

		/** The broker ticker unless an override says otherwise. */
		public String symbolOr(String brokerTicker) {
			return !StringUtils.hasText(this.financeSymbol)
					? brokerTicker : this.financeSymbol;
		}

		/** Thresholds with any per-instrument override applied. */
		public VerdictProperties applyTo(VerdictProperties base) {
			if (Objects.isNull(this.verdictSellProfitPct) && Objects.isNull(this.verdictBuyDipPct)) {
				return base;
			}
			return new VerdictProperties(
					Objects.isNull(this.verdictSellProfitPct) ? base.sellProfitPct() : this.verdictSellProfitPct,
					Objects.isNull(this.verdictBuyDipPct) ? base.buyDipPct() : this.verdictBuyDipPct,
					base.minAbsGain(), base.realert());
		}
	}

	/**
	 * What a report page and a brief draw on: where logos are kept beside it, how many news items a
	 * brief may carry, and how long the alert journal lives. Nothing is written to a file any more.
	 */
	public record ReportProperties(

			@NotNull(message = "agent.reports.output-dir is required")
			String outputDir,

			/**
			 * How many news items a brief may carry per instrument.
			 *
			 * <p>Enforced when the report is built rather than requested of whoever researched it.
			 * The previous system had the same setting and only a skill instruction behind it, so
			 * the number in configuration and the number in the brief were unrelated.
			 */
			@NotNull(message = "agent.reports.max-news-per-instrument is required")
			@PositiveOrZero(message = "agent.reports.max-news-per-instrument cannot be negative")
			Integer maxNewsPerInstrument,

			/**
			 * How many rows a report table shows before it pages.
			 *
			 * <p>Applied only where script runs. The controls are built by the page, so a viewer
			 * that strips script keeps the whole table — the same trade the click-to-sort headers
			 * already make, and the reason this is presentation rather than a cap on the findings.
			 */
			@NotNull(message = "agent.reports.table-page-size is required")
			@Positive(message = "agent.reports.table-page-size must be at least 1")
			Integer tablePageSize,

			/**
			 * How long the alert journal is kept.
			 *
			 * <p>Longer than the chat transcript and the usage tally on purpose: this is the record
			 * that explains an old alert, and the collection is the smallest of the three — a silent
			 * cycle writes nothing at all.
			 */
			@NotNull(message = "agent.reports.journal-retention is required")
			Duration journalRetention) {
	}

	/** Scheduler-wide settings: the lock ceiling. Crons are read in the market-hours zone. */
	public record ScheduleProperties(

			@NotNull(message = "agent.schedule.lock-at-most-for is required")
			Duration lockAtMostFor) {
	}

	/**
	 * When the monitor is allowed to run, and the agent's one civil zone: every cron is read in
	 * it too, set once on the scheduler's clock. Carried explicitly rather than inherited from the
	 * host — a laptop that travels would otherwise silently change when the market is open.
	 */
	public record MarketHoursProperties(

			@NotNull(message = "agent.market-hours.zone is required")
			String zone,

			@NotNull(message = "agent.market-hours.open is required")
			LocalTime open,

			@NotNull(message = "agent.market-hours.close is required")
			LocalTime close,

			@NotEmpty(message = "agent.market-hours.days is required")
			List<DayOfWeek> days) {

		public MarketHoursProperties {
			if (Objects.nonNull(open) && Objects.nonNull(close) && !open.isBefore(close)) {
				throw new IllegalArgumentException("agent.market-hours.open (" + open
						+ ") must be before agent.market-hours.close (" + close + ")");
			}
		}

		/** Whether the monitor's window is open: a trading day, from the open to the close inclusive. */
		public boolean isOpen(Instant now) {
			ZonedDateTime local = now.atZone(ZoneId.of(this.zone));
			return this.days.contains(local.getDayOfWeek()) && !local.toLocalTime().isBefore(this.open)
					&& !local.toLocalTime().truncatedTo(ChronoUnit.MINUTES).isAfter(this.close);
		}
	}
}
