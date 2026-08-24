package capital.scalable.agent.schedule.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeEnrichmentService;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.income.service.IncomeEnrichmentService;
import capital.scalable.agent.portfolio.service.PriceTopUpService;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Keeps the trade history cache warm on its own clock, independent of whether anyone has asked
 * for a P&amp;L report.
 *
 * <p>The report only ever reads that cache now — see
 * {@link TradeNormaliserService#cachedForLedger}.
 *
 * <p>This is the only thing left that writes to it, so how fresh a report can ever be is exactly
 * how often this runs, not how often the report is requested.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TradeHistorySyncScheduleService {

	private final TradeNormaliserService trades;

	private final TradeEnrichmentService enrichment;

	private final IncomeEnrichmentService incomeEnrichment;

	private final ScClient client;

	/** Gives a newly followed name its history, a couple at a time — see {@link PriceTopUpService}. */
	private final PriceTopUpService topUp;

	// Cron from configuration, clock-aligned so the next run reads off a wall clock; the zone
	// is the scheduler's own — see ScheduleConfiguration#schedulerZone.
	@Scheduled(cron = "${agent.broker.history-sync-cron}")
	// The global agent.schedule.lock-at-most-for is the one lock policy; a per-ticker
	// override is possible via the annotation, and deliberately not pre-wired.
	@SchedulerLock(name = "trade-history-sync")
	public void sync() {
		if (!this.trades.caching() || this.client.isOffline()) {
			// Said out loud, because how fresh a P&L report can be is exactly how often this runs:
			// without this line a schedule that never does anything looks the same as one that works.
			log.debug("Trade history sync skipped: caching={} offline={}", this.trades.caching(),
					this.client.isOffline());
			return;   // nothing to keep warm: caching is off, or there is no broker to ask
		}
		try {
			// fetch() returns the full history, so this is what the cache holds after the tick —
			// not what this tick added.
			log.info("Trade history synced: {} trade(s) cached", this.trades.fetch(this.client).size());
			// After the fetch, so a sale that settled this very tick is already eligible. Shares
			// the tick's rate-limit handling: a refusal ends the batch, not the schedule.
			TradeEnrichmentService.Spent spent = this.enrichment.enrichSpending(this.client);
			if (spent.enriched() > 0) {
				log.info("Trade enrichment: {} sale(s) gained their tax breakdown",
						spent.enriched());
			}
			// What the sales left, not a second budget. One ceiling across both kinds, so adding
			// income cannot raise what a tick spends on detail reads — the first income drain is
			// exactly when a doubled ceiling would hurt.
			//
			// Off calls SPENT, not sales enriched: a failed detail fetch costs a call and enriches
			// nothing, so subtracting successes would hand income slots the sales already paid for.
			int incomeEnriched = this.incomeEnrichment.enrich(this.client,
					this.enrichment.batch() - spent.calls());
			if (incomeEnriched > 0) {
				log.info("Income enrichment: {} record(s) gained their gross and withheld figures",
						incomeEnriched);
			}
			// Last, and a couple of names at a time. This tick shares the one scheduler thread
			// with the monitor, so a top-up that ran the whole list would stall a cycle — and the
			// point is only that a newly followed name gains its history without being asked for.
			this.topUp.run();
		}
		catch (RuntimeException ex) {
			// Broad on purpose: a broker failure and a database wobble are both real here, since
			// fetch() both calls the broker and writes the cache.
			//
			// The next tick tries again either way — a stale-by-one-interval cache is not worth
			// stopping the schedule over, same as every other schedule here.
			log.warn("Trade history sync failed: {}: {}", ex.getClass().getSimpleName(),
					ex.getMessage());
		}
	}
}
