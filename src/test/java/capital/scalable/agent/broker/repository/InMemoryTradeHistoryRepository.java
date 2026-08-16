package capital.scalable.agent.broker.repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import capital.scalable.agent.broker.model.ObservedTrade;

/**
 * The fallback for a machine with no database, held to the same contract as the stored one.
 *
 * <p>Including the parts easy to lose: keyed by the broker's transaction id, so a re-write replaces
 * rather than appends, and read back in the broker's own clock order, so a machine without a
 * database does not get a differently ordered ledger from one with it.
 *
 * <p>Nothing survives a restart here, which costs one full re-page and no correctness — the cache
 * is an optimisation over a source of truth that is still the broker.
 */
public class InMemoryTradeHistoryRepository implements TradeHistoryRepository {

	private record Row(ObservedTrade observed, Instant cachedAt) {
	}

	private final Map<String, Row> rows = new LinkedHashMap<>();

	@Override
	public synchronized boolean isEmpty() {
		return this.rows.isEmpty();
	}

	@Override
	public synchronized List<ObservedTrade> cachedBefore(LocalDateTime cutoff) {
		return this.rows.values().stream()
				.map(Row::observed)
				.filter(observed -> observed.at().isBefore(cutoff))
				.sorted(Comparator.comparing(ObservedTrade::at).thenComparing(ObservedTrade::txId))
				.toList();
	}

	@Override
	public synchronized void cache(List<ObservedTrade> trades, Instant at) {
		trades.forEach(observed -> this.rows.put(observed.txId(), new Row(observed, at)));
	}

	@Override
	public synchronized Optional<Instant> oldestWrite() {
		return this.rows.values().stream().map(Row::cachedAt).min(Comparator.naturalOrder());
	}

	@Override
	public synchronized void clear() {
		this.rows.clear();
	}
}
