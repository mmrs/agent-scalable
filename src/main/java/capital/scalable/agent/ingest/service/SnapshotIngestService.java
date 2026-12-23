package capital.scalable.agent.ingest.service;

import java.math.BigDecimal;
import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.engine.model.Holding;
import java.util.stream.Stream;
import java.util.stream.Collectors;
import java.util.Set;
import capital.scalable.agent.portfolio.model.UnpricedHolding;
import java.util.Objects;
import capital.scalable.agent.broker.client.BrokerJson;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;
import java.util.concurrent.locks.ReentrantLock;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.broker.service.NormaliserService;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.portfolio.model.StoredSnapshot;
import capital.scalable.agent.portfolio.service.SnapshotStoreService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Reads holdings, watchlist, overview and cash from the broker and stores them as one snapshot.
 * The only portfolio read in the system; every other caller takes the stored copy.
 *
 * <p>Holdings and the watchlist are not tolerated when they fail: a snapshot missing them is a
 * wrong answer, not a degraded one. The overview and the cash breakdown are, and are stored absent.
 */
@Service
public class SnapshotIngestService {

	private final ScClient client;

	/** One read at a time: a cycle, a manual run and a refresh would each page the broker. */
	private final ReentrantLock running = new ReentrantLock();

	private final NormaliserService normaliser;

	private final InstrumentSettings instruments;

	private final SnapshotStoreService store;

	private final IngestStateService state;

	private final SessionIngestService session;

	private final RateLimitBreakerService breaker;

	private final TradeHistoryRepository trades;

	private final String currency;

	private final Clock clock;

	public SnapshotIngestService(ScClient client, NormaliserService normaliser, InstrumentSettings instruments,
			SnapshotStoreService store, IngestStateService state, SessionIngestService session,
			RateLimitBreakerService breaker, TradeHistoryRepository trades,
			@Value("${agent.currency:EUR}") String currency, Clock clock) {
		this.client = client;
		this.normaliser = normaliser;
		this.instruments = instruments;
		this.store = store;
		this.state = state;
		this.session = session;
		this.breaker = breaker;
		this.trades = trades;
		this.currency = currency;
		this.clock = clock;
	}

	/** One read, stored whole. A failure is recorded, the session reason stored, and rethrown. */
	public StoredSnapshot ingest() {
		boolean waited = !this.running.tryLock();
		if (waited) {
			this.running.lock();
		}
		try {
			if (waited) {
				this.breaker.refuseIfOpen();   // the read waited for may have been the one refused
			}
			return readAndStore();
		}
		finally {
			this.running.unlock();
		}
	}

	/** Whether a read is under way on another thread. */
	public boolean isRunning() {
		return this.running.isLocked() && !this.running.isHeldByCurrentThread();
	}

	private StoredSnapshot readAndStore() {
		this.state.attempted(IngestDataset.SNAPSHOT);
		try {
			StoredSnapshot read = read();
			refuseLostHoldings(read);
			this.store.replace(read);
			this.state.succeeded(IngestDataset.SNAPSHOT);
			return read;
		}
		catch (BrokerException ex) {
			this.state.failed(IngestDataset.SNAPSHOT, ex.getMessage());
			this.session.refused(ex);
			throw ex;
		}
		catch (RuntimeException ex) {
			this.state.failed(IngestDataset.SNAPSHOT, ex.getMessage());
			throw ex;
		}
	}

	/**
	 * Positions that all vanish at once are the broker misreporting, unless the account is worth no more
	 * than its cash or the trade history says each was sold in full.
	 */
	private void refuseLostHoldings(StoredSnapshot read) {
		StoredSnapshot last = this.store.latest().orElse(null);
		if (Objects.isNull(last) || !read.holdings().isEmpty() || (Objects.nonNull(read.total())
				&& Objects.nonNull(read.cash()) && read.total().compareTo(read.cash()) == 0)) {
			return;
		}
		Set<String> lost = positions(last);
		lost.removeAll(positions(read));
		if (lost.isEmpty()) {
			return;
		}
		Map<String, BigDecimal> open = this.trades.all().stream().filter(trade -> !trade.cancelled())
				.collect(Collectors.toMap(trade -> trade.trade().isin(), trade -> trade.trade().kind() == Trade.Kind.SELL
						? trade.trade().quantity().negate() : trade.trade().quantity(), BigDecimal::add));
		lost.removeIf(isin -> open.containsKey(isin) && open.get(isin).signum() <= 0);
		if (!lost.isEmpty()) {
			throw new IllegalStateException("The broker named none of the holdings it had, and " + lost.size()
					+ " of them are not sold in full; the last read was kept.");
		}
	}

	/** A position the broker gave no ISIN for is left out: no trade could ever account for it. */
	private static Set<String> positions(StoredSnapshot read) {
		return Stream.concat(read.holdings().stream().map(Holding::isin),
				UnpricedHolding.in(read.issues()).stream().map(UnpricedHolding::isin))
				.filter(isin -> !"?".equals(isin)).collect(Collectors.toSet());
	}

	private StoredSnapshot read() {
		long before = this.client.invocationCountOnThisThread();
		NormaliserService.Result positions = this.normaliser
				.normaliseHoldings(this.client.run("broker holdings"), this.currency);
		JsonNode overview = optional("broker overview");
		JsonNode cashBreakdown = optional("broker cash-breakdown");
		NormaliserService.WatchResult watched = this.normaliser
				.watchlistOf(this.client.run("broker watchlist"), this.currency);

		// Every ISIN this read touched, so an instrument nothing knows about becomes a row somebody
		// can see. Holdings included: one without a market-data symbol is invisible to earnings and news.
		Map<String, String> seen = new LinkedHashMap<>();
		positions.holdings().forEach(holding -> seen.putIfAbsent(holding.isin(), given(holding.isin(), holding.name())));
		watched.items().forEach(item -> seen.putIfAbsent(item.isin(), given(item.isin(), item.name())));
		UnpricedHolding.in(positions.issues()).stream().filter(held -> !"?".equals(held.isin()))
				.forEach(held -> seen.putIfAbsent(held.isin(), given(held.isin(), held.name())));
		watched.unpricedIsins().forEach(isin -> seen.putIfAbsent(isin, null));
		this.instruments.observe(seen);

		List<String> unpriced = new ArrayList<>(positions.unpricedIsins());
		unpriced.addAll(watched.unpricedIsins());
		return new StoredSnapshot(this.clock.instant(), this.currency, positions.holdings(), watched.items(),
				BrokerJson.decimal(overview, "result.valuation.total"),
				BrokerJson.decimal(cashBreakdown, "result.cash_balance"), unpriced, positions.issues(),
				this.client.invocationCountOnThisThread() - before);
	}

	/** The normaliser names a nameless record by its ISIN; stored, that would keep the real name out for good. */
	private static String given(String isin, String name) {
		return isin.equals(name) ? null : name;
	}

	/** A read whose failure must not cost the caller its holdings: nothing depends on these two. */
	private JsonNode optional(String command) {
		try {
			return this.client.run(command);
		}
		catch (BrokerException.RateLimited ex) {
			throw ex;   // reading on would press a broker that has just refused
		}
		catch (RuntimeException ex) {
			return null;
		}
	}
}
