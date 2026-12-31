package capital.scalable.agent.ingest.service;

import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.schedule.service.RateLimitBreakerService;
import capital.scalable.agent.schedule.service.SnapshotCaptureService;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.broker.service.TradeEnrichmentService;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.repository.CashFlowHistoryRepository;
import capital.scalable.agent.ingest.service.IncomeEnrichmentService;
import capital.scalable.agent.ingest.service.PriceTopUpService;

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

	/** What the console reads as this dataset's freshness; the scheduled tick records it as a manual refresh does. */
	private final IngestStateService state;

	/** Told of a refusal, so a session that ended is known from this read as from any other. */
	private final SessionIngestService session;

	/** Shared with the monitor, so a refusal of either pauses both. */
	private final RateLimitBreakerService breaker;

	private final CashFlowHistoryRepository cash;

	/** Read again when cash moved: outside market hours nothing else would refresh the total. */
	private final SnapshotIngestService snapshot;

	private final SnapshotCaptureService captures;

	/** Cash moved and the total has not been read since; touched only under the lock. */
	private boolean totalOwed;

	/** One read at a time: a tick and a refresh would each page the broker for the same window. */
	private final ReentrantLock running = new ReentrantLock();

	// Fired by IngestSchedulerService on the live agent.ingest.transactions.cron, under the trade-history-sync lock.
	public void sync() {
		if (this.breaker.isOpen()) {
			log.debug("Trade history sync skipped: rate limited for another {}s", this.breaker.secondsRemaining());
			return;
		}
		try {
			read();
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

	/**
	 * One read, recorded either way. A failure is rethrown, so a person who asked for it hears of it.
	 *
	 * @return false when there was nothing to read: caching is off, or there is no broker
	 */
	public boolean read() {
		if (!this.trades.caching() || this.client.isOffline()) {
			// Said out loud, because how fresh a P&L report can be is exactly how often this runs:
			// without this line a schedule that never does anything looks the same as one that works.
			log.debug("Trade history sync skipped: caching={} offline={}", this.trades.caching(),
					this.client.isOffline());
			return false;   // nothing to keep warm: caching is off, or there is no broker to ask
		}
		boolean waited = !this.running.tryLock();
		if (waited) {
			this.running.lock();
		}
		try {
			if (waited) {
				this.breaker.refuseIfOpen();   // the read waited for may have been the one refused
			}
			this.state.attempted(IngestDataset.TRANSACTIONS);
			List<ObservedCashFlow> movements = this.cash.all();
			try {
				// fetch() returns the full history, so this is what the cache holds after the tick —
				// not what this tick added.
				log.info("Trade history synced: {} trade(s) cached", this.trades.fetch(this.client).size());
			}
			catch (RuntimeException ex) {
				this.state.failed(IngestDataset.TRANSACTIONS, ex.getMessage());
				refused(ex);
				throw ex;
			}
			this.state.succeeded(IngestDataset.TRANSACTIONS);
			if (details()) {
				this.state.succeeded(IngestDataset.TRANSACTIONS);   // again, so a page shows the new figures
			}
			this.totalOwed |= !this.cash.all().equals(movements);
			if (this.totalOwed && !this.breaker.isOpen()) {
				refreshTotal();
			}
			return true;
		}
		finally {
			this.running.unlock();
		}
	}

	/**
	 * A changed movement against the total read before it would show as profit or loss until the market
	 * opens. A read that fails stays owed to the next tick.
	 */
	private void refreshTotal() {
		try {
			this.snapshot.ingest();
			this.totalOwed = false;
			this.captures.captureStored();
		}
		catch (RuntimeException ex) {
			refused(ex);
			log.warn("Account total not refreshed after a cash movement: {}: {}", ex.getClass().getSimpleName(),
					ex.getMessage());
		}
	}

	/** Whether a read is under way on another thread. */
	public boolean isRunning() {
		return this.running.isLocked() && !this.running.isHeldByCurrentThread();
	}

	/**
	 * The tax, income and price details of what is stored. A refusal ends the batch and is recorded,
	 * but the trades themselves are in, so the read stays a success.
	 *
	 * @return whether any record gained something
	 */
	private boolean details() {
		int gained = 0;
		try {
			// After the fetch, so a sale that settled this very tick is already eligible.
			TradeEnrichmentService.Spent spent = this.enrichment.enrichSpending(this.client);
			gained += spent.enriched();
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
			TradeEnrichmentService.Spent income = this.incomeEnrichment.enrichSpending(this.client,
					this.enrichment.batch() - spent.calls());
			gained += income.enriched();
			if (income.enriched() > 0) {
				log.info("Income enrichment: {} record(s) gained their gross and withheld figures",
						income.enriched());
			}
			// A couple of names at a time: the point is only that a newly followed name gains its
			// history without being asked for.
			this.topUp.run();
			if (this.breaker.isOpen()) {
				return gained > 0;   // the top-up keeps its refusal to itself; reading on would press
			}
			// After the tax and the income, on what they left of the same ceiling.
			int priced = this.enrichment.priceTrades(this.client,
					this.enrichment.batch() - spent.calls() - income.calls());
			gained += priced;
			if (priced > 0) {
				log.info("Trade prices: {} trade(s) gained their execution price", priced);
			}
		}
		catch (RuntimeException ex) {
			refused(ex);
			log.warn("Trade details stopped early: {}: {}", ex.getClass().getSimpleName(), ex.getMessage());
		}
		return gained > 0;
	}

	private void refused(RuntimeException ex) {
		if (ex instanceof BrokerException.RateLimited limited && limited.isRefusal()) {
			this.breaker.trip();
		}
		if (ex instanceof BrokerException refusal) {
			this.session.refused(refusal);
		}
	}
}
