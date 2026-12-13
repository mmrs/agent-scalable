package capital.scalable.agent.migration;

import java.util.List;

import capital.scalable.agent.config.SettingsStore;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/** Removes the plumbing keys that moved to application.yaml, which already wins over a stored copy. */
@ChangeUnit(id = "retirePlumbingSettings-042", order = "042", author = "system")
public class M042RetirePlumbingSettings {

	static final List<String> RETIRED = List.of(
			"agent.broker.cash-kinds",
			"agent.broker.enrichment-batch",
			"agent.broker.history-cache",
			"agent.broker.history-refetch-window",
			"agent.broker.income-kinds",
			"agent.broker.reconcile-every",
			"agent.broker.retry-attempts",
			"agent.broker.retry-backoff",
			"agent.broker.retry-multiplier",
			"agent.broker.session-mode-ttl",
			"agent.broker.timeout",
			"agent.broker.session-expiry.cron",
			"agent.broker.session-expiry.lifetime",
			"agent.currency",
			"agent.earnings.calendar.backfill-within",
			"agent.earnings.calendar.cron",
			"agent.earnings.calendar.horizon",
			"agent.earnings.calendar.moved-within",
			"agent.earnings.calendar.report-lag",
			"agent.earnings.calendar.settle-back",
			"agent.earnings.calendar.stale-after",
			"agent.earnings.calendar.sweep",
			"agent.earnings.cron",
			"agent.earnings.reaction.eps-check-min-quarters",
			"agent.earnings.reaction.eps-mismatch-ratio",
			"agent.earnings.reaction.same-report-within",
			"agent.instrument-table.refresh",
			"agent.jobs.keep-runs-for",
			"agent.market.min-request-interval",
			"agent.market.timeout",
			"agent.monitor.rate-limit-cool-off",
			"agent.notifications.timeout",
			"agent.power.read-timeout",
			"agent.prices.backfill-batch",
			"agent.prices.backfill-coverage-pct",
			"agent.prices.backfill-pause",
			"agent.prices.backfill-timeframe",
			"agent.prices.implausible-move-pct",
			"agent.prices.split-ratio-tolerance",
			"agent.reminders.cron",
			"agent.schedule.lock-at-most-for",
			"agent.reports.logo-max-bytes",
			"agent.reports.logo-timeout",
			"agent.reports.logo-url-template");

	private final MongoTemplate mongo;

	public M042RetirePlumbingSettings(MongoTemplate mongo) {
		this.mongo = mongo;
	}

	@Execution
	public void apply() {
		for (String key : RETIRED) {
			this.mongo.remove(new Query(Criteria.where("_id").is(key)), SettingsStore.COLLECTION);
		}
	}

	@RollbackExecution
	public void rollback() {
		// Nothing: an older jar seeds them back.
	}
}
