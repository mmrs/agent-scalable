package capital.scalable.agent.portfolio.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;

/**
 * One stored portfolio read, as the domain's own types.
 *
 * @param total the broker's account total, cash included; null when the broker gave none
 * @param cash the cash balance; null when that read failed
 * @param unpricedIsins named by the broker but given no price in this read
 * @param brokerCalls what the read cost at the broker
 */
public record StoredSnapshot(Instant observedAt, String currency, List<Holding> holdings,
		List<WatchItem> watchlist, BigDecimal total, BigDecimal cash, List<String> unpricedIsins,
		List<String> issues, long brokerCalls) {

	public StoredSnapshot {
		holdings = List.copyOf(holdings);
		watchlist = List.copyOf(watchlist);
		unpricedIsins = List.copyOf(unpricedIsins);
		issues = List.copyOf(issues);
	}
}
