package capital.scalable.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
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


	/**
	 * The agent has one civil zone. The schedule zone exists as its own key so scheduler
	 * settings live in one section, not so a second zone can disagree with the first.
	 */
	@AssertTrue(message = "agent.schedule.zone must equal agent.market-hours.zone — the agent "
			+ "has one civil zone, and two that could disagree is a bug waiting to happen")
	public boolean isScheduleZoneTheCivilZone() {
		return Objects.isNull(this.schedule) || Objects.isNull(this.marketHours)
				|| Objects.equals(this.schedule.zone(), this.marketHours.zone());
	}

	/** How often the monitor runs. */
	public record MonitorProperties(

			@NotNull(message = "agent.monitor.interval is required")
			Duration interval,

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
	 * Where reports are written, and under what name.
	 *
	 * <p>The filename patterns are {@code DateTimeFormatter} patterns, not strftime. Literal text in
	 * them is quoted, since an unquoted letter is a field: {@code Portfolio Brief.html} would
	 * otherwise be parsed as pattern characters.
	 */
	public record ReportProperties(

			@NotNull(message = "agent.reports.output-dir is required")
			String outputDir,

			@NotNull(message = "agent.reports.portfolio-filename is required")
			String portfolioFilename,

			@NotNull(message = "agent.reports.pnl-filename is required")
			String pnlFilename,

			@NotNull(message = "agent.reports.volume-filename is required")
			String volumeFilename,

			@NotNull(message = "agent.reports.projection-filename is required")
			String projectionFilename,

			@NotNull(message = "agent.reports.cash-flow-filename is required")
			String cashFlowFilename,

			@NotNull(message = "agent.reports.market-filename is required")
			String marketFilename,

			@NotNull(message = "agent.reports.alerts-filename is required")
			String alertsFilename,

			/** All literal: the reaction report is one rolling file, not one per day. */
			@NotNull(message = "agent.reports.earnings-reaction-filename is required")
			String earningsReactionFilename,

			/**
			 * How many news items a brief may carry per instrument.
			 *
			 * <p>Enforced when the report is built rather than requested of whoever researched it.
			 * The previous system had the same setting and only a skill instruction behind it, so
			 * the number in configuration and the number in the brief were unrelated.
			 */
			@NotNull(message = "agent.reports.max-news-per-instrument is required")
			Integer maxNewsPerInstrument,

			/**
			 * How many rows a report table shows before it pages.
			 *
			 * <p>Applied only where script runs. The controls are built by the page, so a viewer
			 * that strips script keeps the whole table — the same trade the click-to-sort headers
			 * already make, and the reason this is presentation rather than a cap on the findings.
			 */
			@NotNull(message = "agent.reports.table-page-size is required")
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

		/**
		 * Every filename pattern formats to one plain name inside the archive. A pattern decides a
		 * path, and it is editable from the console, so a separator, a parent step or a pattern
		 * that does not parse is refused here, before any report is written with it.
		 */
		@AssertTrue(message = "agent.reports.*-filename must each format to a plain file name, "
				+ "with no slash, backslash, '..' or leading dot")
		public boolean isEveryFilenamePlain() {
			for (String pattern : filenamePatterns()) {
				if (Objects.isNull(pattern)) {
					continue;
				}
				String name;
				try {
					name = DateTimeFormatter.ofPattern(pattern)
							.format(LocalDate.of(2026, 1, 1));
				}
				catch (IllegalArgumentException | DateTimeException ex) {
					return false;   // does not parse, or names a time a date cannot give
				}
				// The folder comes from the pattern's literal, not the formatted name: check both.
				for (String part : List.of(name,
						ReportFilenames.folderName(pattern))) {
					if (part.isBlank() || part.contains("/") || part.contains("\\")
							|| part.contains("..") || part.startsWith(".")) {
						return false;
					}
				}
			}
			return true;
		}

		/** Every kind's pattern, in one place for both checks. */
		private List<String> filenamePatterns() {
			return Arrays.asList(this.portfolioFilename, this.pnlFilename, this.volumeFilename,
					this.projectionFilename, this.cashFlowFilename, this.marketFilename,
					this.alertsFilename, this.earningsReactionFilename);
		}

		/**
		 * Each kind keeps its own folder: two patterns naming one folder would list each other's
		 * reports, and two identical ones would overwrite each other's files.
		 */
		@AssertTrue(message = "agent.reports.*-filename must each name a folder no other kind, and "
				+ "not the Settings export, uses")
		public boolean isEveryFolderOwn() {
			List<String> patterns = filenamePatterns();
			if (patterns.stream().anyMatch(Objects::isNull)) {
				return true;
			}
			List<String> folders = patterns.stream().map(ReportFilenames::folderName)
					.map(name -> name.toLowerCase(Locale.ROOT)).toList();
			return folders.stream().distinct().count() == folders.size()
					&& !folders.contains(ReportFilenames.SETTINGS_FOLDER.toLowerCase(Locale.ROOT));
		}
	}

	/**
	 * When the monitor is allowed to run. Times are local to the exchange's zone, which is
	 * carried explicitly rather than inherited from the host — a laptop that travels would
	 * otherwise silently change when the agent considers the market open.
	 */
	/**
	 * Scheduler-wide settings: the zone every cron expression is read in, and the lock ceiling.
	 *
	 * <p>The zone is set once on the scheduler's clock rather than per annotation, so a fifth
	 * ticker cannot forget it. It must equal the market-hours zone — see the class-level check.
	 */
	public record ScheduleProperties(

			@NotNull(message = "agent.schedule.zone is required")
			String zone,

			@NotNull(message = "agent.schedule.lock-at-most-for is required")
			Duration lockAtMostFor) {
	}

	public record MarketHoursProperties(

			@NotNull(message = "agent.market-hours.zone is required")
			String zone,

			@NotNull(message = "agent.market-hours.open is required")
			LocalTime open,

			@NotNull(message = "agent.market-hours.close is required")
			LocalTime close,

			@NotEmpty(message = "agent.market-hours.days is required")
			List<DayOfWeek> days) {
	}
}
