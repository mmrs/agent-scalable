package capital.scalable.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;

/**
 * Which reports are generated on their own, and when.
 *
 * <p>Every cron is Berlin wall time — the scheduler's zone — and is checked at bind time, so a
 * typo stops the launch naming its key instead of leaving a report silently unscheduled. Each kind
 * names a list and fires at every entry.
 */
@Validated
@ConfigurationProperties(prefix = "agent.scheduled-reports")
public record ScheduledReportsProperties(

		/** How often the schedule is looked at; {@code "-"} registers no timer at all. */
		@NotBlank(message = "agent.scheduled-reports.tick is required")
		String tick,

		@Valid @NotNull(message = "agent.scheduled-reports.pnl is required")
		Schedule pnl,

		/** Trading volume, from the same cached trades as the P&L; spends no tokens. */
		@Valid @NotNull(message = "agent.scheduled-reports.volume is required")
		Schedule volume,

		/** Net contribution and the projection; the monitor's fresh read, else three, no tokens. */
		@Valid @NotNull(message = "agent.scheduled-reports.projection is required")
		Schedule projection,

		/** Money in and out, from the cached cash movements; no broker read, no tokens. */
		@Valid @NotNull(message = "agent.scheduled-reports.cash-flow is required")
		Schedule cashFlow,

		@Valid @NotNull(message = "agent.scheduled-reports.portfolio is required")
		PortfolioSchedule portfolio,

		@Valid @NotNull(message = "agent.scheduled-reports.market is required")
		Schedule market,

		/** The alert journal, which is a rendering of rows the monitor already wrote. */
		@Valid @NotNull(message = "agent.scheduled-reports.alerts is required")
		Schedule alerts,

		/** Price change after each earnings report, from stored calendar and bars; no tokens. */
		@Valid @NotNull(message = "agent.scheduled-reports.earnings-reaction is required")
		Schedule earningsReaction,

		/**
		 * The chat provider the model-backed kinds run on, by its name under
		 * {@code agent.chat.providers}; blank follows {@code agent.chat.default-provider}.
		 */
		String modelProvider,

		/**
		 * The reasoning effort of those runs, always named: a "provider's own" choice read as a
		 * value on the console while meaning whatever the yaml said. Null only in tests.
		 */
		Effort modelEffort,

		/**
		 * What these reports run on through each chat provider, keyed by the provider's name.
		 * Protected, so it comes from the yaml only; chat never reads it.
		 */
		Map<String, ReportProvider> providers) implements Supplier<ScheduledReportsProperties> {

	/** One chat provider as the reports use it. */
	public record ReportProvider(String model) {
	}

	/** The report model for a provider, or null where none is named. */
	public String modelFor(String provider) {
		ReportProvider entry = this.providers.get(provider);
		return Objects.isNull(entry) || !StringUtils.hasText(entry.model()) ? null : entry.model();
	}

	/** The efforts both chat CLIs accept. */
	public enum Effort {
		LOW, MEDIUM, HIGH, XHIGH;

		/** The CLI's spelling. */
		public String flag() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/** A record is its own fixed supplier: a test passes one where a reader takes live settings. */
	@Override
	public ScheduledReportsProperties get() {
		return this;
	}


	public ScheduledReportsProperties {
		providers = Objects.isNull(providers) ? Map.of() : Map.copyOf(providers);
		if (StringUtils.hasText(tick) && !Scheduled.CRON_DISABLED.equals(tick)) {
			requireCron("agent.scheduled-reports.tick", tick);
		}
		if (Objects.nonNull(pnl)) {
			pnl.check("pnl");
		}
		if (Objects.nonNull(volume)) {
			volume.check("volume");
		}
		if (Objects.nonNull(projection)) {
			projection.check("projection");
		}
		if (Objects.nonNull(cashFlow)) {
			cashFlow.check("cash-flow");
		}
		if (Objects.nonNull(portfolio)) {
			portfolio.check();
		}
		if (Objects.nonNull(market)) {
			market.check("market");
		}
		if (Objects.nonNull(alerts)) {
			alerts.check("alerts");
		}
		if (Objects.nonNull(earningsReaction)) {
			earningsReaction.check("earnings-reaction");
		}
	}

	/** One report kind: whether it runs, and when. */
	public record Schedule(

			/** Required; checked per kind in the outer record, so the message names the key. */
			Boolean enabled,

			List<String> cron) {

		public boolean isEnabled() {
			return Boolean.TRUE.equals(this.enabled);
		}

		void check(String kind) {
			if (Objects.isNull(this.enabled)) {
				throw new IllegalArgumentException(
						"agent.scheduled-reports." + kind + ".enabled is required");
			}
			checkCron(kind, isEnabled(), this.cron);
		}
	}

	/** The portfolio brief, which also chooses whether news and earnings are researched. */
	public record PortfolioSchedule(

			@NotNull(message = "agent.scheduled-reports.portfolio.enabled is required")
			Boolean enabled,

			List<String> cron,

			@NotNull(message = "agent.scheduled-reports.portfolio.research is required")
			Boolean research) {

		public boolean isEnabled() {
			return Boolean.TRUE.equals(this.enabled);
		}

		public boolean isResearched() {
			return Boolean.TRUE.equals(this.research);
		}

		void check() {
			checkCron("portfolio", isEnabled(), this.cron);
		}
	}

	/**
	 * An enabled kind needs a cron; any cron present must parse, enabled or not — switching a kind
	 * on later must not be the moment its typo surfaces.
	 *
	 * <p>A bare string binds split at its commas, so one holding a comma fails here, never fires.
	 */
	private static void checkCron(String kind, boolean enabled, List<String> crons) {
		String key = "agent.scheduled-reports." + kind + ".cron";
		if (Objects.isNull(crons) || crons.isEmpty()) {
			if (enabled) {
				throw new IllegalArgumentException(key + " is required while " + kind
						+ " is enabled");
			}
			return;
		}
		crons.forEach(each -> requireCron(key, each));
	}

	private static void requireCron(String key, String cron) {
		if (!StringUtils.hasText(cron) || !CronExpression.isValidExpression(cron)) {
			throw new IllegalArgumentException(key + " = \"" + cron
					+ "\" is not a valid cron expression (six fields, seconds first; one list item"
					+ " per expression)");
		}
	}
}
