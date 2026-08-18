package capital.scalable.agent.schedule.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.TradeNormaliserService;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Keeps the trade history cache warm on its own clock, independent of whether anyone has asked
 * for a P&amp;L report.
 *
 * <p>The report only ever reads that cache now — see {@link TradeNormaliserService#cached}. This
 * is the only thing left that writes to it, so how fresh a report can ever be is exactly how
 * often this runs, not how often the report is requested.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TradeHistorySyncScheduleService {

	private final TradeNormaliserService trades;

	private final ScClient client;

	// Interval from configuration; nothing about timing lives outside the application.
	@Scheduled(fixedRateString = "${agent.broker.history-sync-interval}")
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
