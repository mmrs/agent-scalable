package capital.scalable.agent.config;

import java.util.List;
import java.util.Objects;

import org.springframework.boot.context.properties.source.ConfigurationPropertyName;

/**
 * Which {@code agent.*} keys may come from the {@code settings} collection, and which of those apply
 * without a restart.
 *
 * <p>The protected list is a property of the code, not of what the database holds: a document for a
 * protected key is skipped on every read, and {@code application.yaml}, which holds them all, wins
 * over the database besides. Adding to it tightens; removing from it is the user's, by hand.
 *
 * <p>Every key is restart until its readers read through {@code SettingsService} at the moment of
 * use; only then is it listed live, with a test that changes it and watches the reader see it.
 */
public final class SettingsCatalogue {

	/**
	 * Chat, security, the console, browser push keys, the shutdown copy, the sign-in, secrets and host paths. The
	 * broker's own session path is not named here, by its one-reader rule; yaml wins for it anyway.
	 */
	public static final List<String> PROTECTED = List.of(
			"agent.settings",
			"agent.mode",
			"agent.security",
			"agent.chat",
			"agent.console",
			"agent.push",
			"agent.power.shutdown-after",
			"agent.market.api-key",
			"agent.broker.executable",
			"agent.broker.sign-in",
			"agent.broker.fixtures",
			"agent.reports.output-dir",
			"agent.reports.logo-cache-dir");

	/** Read at the moment of use; everything else applies at the next start. */
	public static final List<String> LIVE = List.of(
			"agent.account-value",
			"agent.watch",
			"agent.alerts",
			"agent.prices",
			"agent.projection",
			"agent.jobs",
			"agent.monitor.rate-limit-cool-off",
			// Not the poll or the switch: a timer and a bean. The deadline it quotes is protected.
			"agent.power.alert-after",
			// Not the cron, which is a timer.
			"agent.broker.session-expiry.lifetime",
			"agent.broker.session-expiry.remind-before",
			// Not its cron or switch: those decide at startup whether and when the job runs.
			"agent.pnl-notice.amounts",
			"agent.pnl-notice.closes",
			"agent.pnl-notice.days",
			"agent.pnl-notice.running",
			"agent.pnl-notice.when-nothing-sold",
			// Earnings and reminders, less their crons, ticks, switches and the calendar's TTL.
			"agent.earnings.calendar.backfill-within",
			"agent.earnings.calendar.horizon",
			"agent.earnings.calendar.moved-within",
			"agent.earnings.calendar.report-lag",
			"agent.earnings.calendar.settle-back",
			"agent.earnings.calendar.stale-after",
			"agent.earnings.calendar.sweep",
			"agent.earnings.days",
			"agent.earnings.include-portfolio-pnl",
			"agent.earnings.move-alert-pct",
			"agent.earnings.reaction",
			"agent.earnings.times",
			"agent.earnings.tomorrow-from",
			"agent.earnings.watchlist",
			"agent.reminders.before-close",
			"agent.reminders.grace",
			"agent.reminders.morning-before",
			// The lines too, now that the monitor, the brief and threshold_list all read them here.
			"agent.verdict",
			"agent.market-hours.open",
			"agent.market-hours.close",
			"agent.market-hours.days",
			"agent.reports.alerts-filename",
			"agent.reports.cash-flow-filename",
			"agent.reports.earnings-reaction-filename",
			"agent.reports.market-filename",
			"agent.reports.max-news-per-instrument",
			"agent.reports.pnl-filename",
			"agent.reports.portfolio-filename",
			"agent.reports.projection-filename",
			"agent.reports.table-page-size",
			"agent.reports.volume-filename",
			"agent.scheduled-reports.portfolio.research",
			// Each scheduled report's switch: the scheduler asks it at every run, whatever the start.
			"agent.scheduled-reports.alerts.enabled",
			"agent.scheduled-reports.cash-flow.enabled",
			"agent.scheduled-reports.earnings-reaction.enabled",
			"agent.scheduled-reports.market.enabled",
			"agent.scheduled-reports.pnl.enabled",
			"agent.scheduled-reports.portfolio.enabled",
			"agent.scheduled-reports.projection.enabled",
			"agent.scheduled-reports.volume.enabled",
			// And its times: the tick re-reads them each minute. Not the tick, which is a timer.
			"agent.scheduled-reports.alerts.cron",
			"agent.scheduled-reports.cash-flow.cron",
			"agent.scheduled-reports.earnings-reaction.cron",
			"agent.scheduled-reports.market.cron",
			"agent.scheduled-reports.pnl.cron",
			"agent.scheduled-reports.portfolio.cron",
			"agent.scheduled-reports.projection.cron",
			"agent.scheduled-reports.volume.cron");

	private SettingsCatalogue() {
	}

	public static boolean isProtected(String key) {
		return under(key, PROTECTED);
	}

	public static boolean isLive(String key) {
		return under(key, LIVE);
	}

	/**
	 * {@code agent.watch.up[0]} is under {@code agent.watch}; {@code agent.watchlist} is not. Compared
	 * as Spring binds, ignoring case and dashes, so {@code agent.C-hat.enabled} is under
	 * {@code agent.chat}: a spelling the exact text would miss still reaches the same property.
	 */
	private static boolean under(String key, List<String> roots) {
		ConfigurationPropertyName name = ConfigurationPropertyName.adapt(
				Objects.toString(key, "").strip(), '.');
		return roots.stream().map(ConfigurationPropertyName::of)
				.anyMatch(root -> root.equals(name) || root.isAncestorOf(name));
	}
}
