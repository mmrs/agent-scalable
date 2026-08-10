package capital.scalable.agent.config;

import java.time.Duration;
import java.time.LocalTime;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.DayOfWeek;

/**
 * Every tunable the agent has, bound in one place.
 *
 * <p>The rule this type exists to keep: no threshold, window or cooldown is defined in code.
 * Validation is what enforces it — a missing value fails the context at startup and names the
 * property, which is stricter than Spring's relaxed binding would be on its own and matches the
 * behaviour of the Python loader it replaces.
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

		@Valid @NotNull(message = "agent.watch is required")
		WatchProperties watch,

		@Valid @NotNull(message = "agent.reports is required")
		ReportProperties reports,

		@Valid @NotNull(message = "agent.usage is required")
		UsageProperties usage,

		/** Per-instrument overrides. Absent is legitimate; an empty list is not an error. */
		List<InstrumentProperties> instruments) {

	public AgentProperties {
		instruments = instruments == null ? List.of() : List.copyOf(instruments);
	}

	/** The overrides applying to one instrument, or empty when it has none. */
	public InstrumentProperties instrumentFor(String isin) {
		return this.instruments.stream()
				.filter(instrument -> instrument.isin().equalsIgnoreCase(isin))
				.findFirst()
				.orElse(InstrumentProperties.none(isin));
	}

	/** How often the monitor runs, and how long its output is kept. */
	public record MonitorProperties(

			@NotNull(message = "agent.monitor.interval is required")
			Duration interval,

			/**
			 * Retention for stored snapshots. This server keeps no snapshot store, so nothing
			 * expires by it yet; it stays bound because the Python side prunes by it and the two
			 * configurations are compared key for key until cutover.
			 */
			@NotNull(message = "agent.monitor.snapshot-retention is required")
			Duration snapshotRetention) {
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
			@NotNull(message = "agent.watch.up-percent is required") java.math.BigDecimal upPercent,
			@NotNull(message = "agent.watch.down-percent is required")
			java.math.BigDecimal downPercent) {

		public boolean isEnabled() {
			return Boolean.TRUE.equals(this.enabled);
		}
	}

	/**
	 * One instrument's overrides.
	 *
	 * @param financeSymbol the symbol the market-data API knows this by, when the broker's ticker
	 *     is absent or different. The shipped configuration carries 78 of these, so ignoring them
	 *     means reporting no earnings at all while appearing to work.
	 * @param muted the holding still receives a verdict; it simply never alerts
	 */
	public record InstrumentProperties(
			String isin,
			String name,
			String financeSymbol,
			Boolean muted,
			String note,
			java.math.BigDecimal verdictSellProfitPct,
			java.math.BigDecimal verdictBuyDipPct) {

		static InstrumentProperties none(String isin) {
			return new InstrumentProperties(isin, null, null, null, null, null, null);
		}

		public boolean isMuted() {
			return Boolean.TRUE.equals(this.muted);
		}

		/** The broker ticker unless an override says otherwise. */
		public String symbolOr(String brokerTicker) {
			return (this.financeSymbol == null || this.financeSymbol.isBlank())
					? brokerTicker : this.financeSymbol;
		}

		/** Thresholds with any per-instrument override applied. */
		public VerdictProperties applyTo(VerdictProperties base) {
			if (this.verdictSellProfitPct == null && this.verdictBuyDipPct == null) {
				return base;
			}
			return new VerdictProperties(
					this.verdictSellProfitPct == null ? base.sellProfitPct() : this.verdictSellProfitPct,
					this.verdictBuyDipPct == null ? base.buyDipPct() : this.verdictBuyDipPct,
					base.minAbsGain(), base.sellRealertUpPct(), base.sellRealertDownPct(),
					base.buyRealertUpPct(), base.buyRealertDownPct());
		}
	}

	/**
	 * Where reports are written, and under what name.
	 *
	 * <p>The filename patterns are {@code DateTimeFormatter} patterns generated from the
	 * strftime forms in {@code agent.toml}. Literal text in them is quoted, since an unquoted
	 * letter is a field: {@code Portfolio Brief.html} would otherwise be parsed as pattern
	 * characters.
	 */
	public record ReportProperties(

			@NotNull(message = "agent.reports.output-dir is required")
			String outputDir,

			@NotNull(message = "agent.reports.portfolio-filename is required")
			String portfolioFilename,

			@NotNull(message = "agent.reports.pnl-filename is required")
			String pnlFilename,

			@NotNull(message = "agent.reports.market-filename is required")
			String marketFilename,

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
			 * Whether the brief's watchlist table carries a day-change column.
			 *
			 * <p>Off by default because it is not free. The broker's watchlist response has no
			 * previous close in it, so the figure exists only after one quote call per watched
			 * name — around twenty seconds and sixty-odd extra account reads on a list this size.
			 * Off, the column is not rendered at all rather than rendered empty: a column of
			 * dashes reads as a broken report, not as a figure the broker does not supply.
			 *
			 * <p>The market-data provider could answer more cheaply and is deliberately not used
			 * here: it maps the European names to US depositary receipts, so it would return a
			 * different instrument's move, in another currency and session, beside a euro price.
			 */
			// No convenience constructor beside this one. A second constructor on a record bound by
			// @ConfigurationProperties leaves Spring with two candidates, it binds neither, and the
			// failure surfaces as "agent.reports is required" — the whole block missing rather than
			// the one field that was added.
			@NotNull(message = "agent.reports.watchlist-day-change is required")
			Boolean watchlistDayChange) {
	}

	/**
	 * When the monitor is allowed to run. Times are local to the exchange's zone, which is
	 * carried explicitly rather than inherited from the host — a laptop that travels would
	 * otherwise silently change when the agent considers the market open.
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
	}
}
