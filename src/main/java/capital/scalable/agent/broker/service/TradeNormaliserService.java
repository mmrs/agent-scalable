package capital.scalable.agent.broker.service;

import java.util.function.Predicate;
import capital.scalable.agent.broker.client.BrokerJson;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.function.Function;

import tools.jackson.databind.JsonNode;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.broker.model.ObservedTrade;
import capital.scalable.agent.cash.repository.CashFlowHistoryRepository;
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.income.model.IncomeKind;
import capital.scalable.agent.income.model.ObservedIncome;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.broker.repository.TradeHistoryRepository;
import capital.scalable.agent.engine.model.Trade;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Turns the broker's transaction history into the trades the FIFO ledger consumes.
 *
 * <p>Three filters, each of which changes a realized figure if it is wrong:
 *
 * <ul>
 * <li><b>Only settled trades</b> — a pending sale has not happened. This filter once silently ate a
 * parity scenario whose synthetic trade inherited {@code PENDING}.
 * <li><b>No cancellations</b> — a cancelled order is not a trade.
 * <li><b>Buys and sells only</b> — dividends, fees and transfers move cash without opening or closing
 * a position, so counting them attributes a gain to the wrong event.
 * </ul>
 *
 * <p>Chronological and stable: FIFO is meaningless on unordered input, and two trades on one day must
 * resolve the same way every run.
 */
@Slf4j
@Service
public class TradeNormaliserService {

	// TradeHistoryRepository.TERMINAL_SALE_STATUSES is this list minus "filled"; a spelling
	// added here must be added there, or sales under it are cached but never enriched.
	private static final List<String> COMPLETED =
			List.of("settled", "executed", "filled", "completed", "done");

	/**
	 * The statuses a cash movement is admitted under: the terminal ones, plus {@code confirmed}.
	 *
	 * <p>Wider than {@link #COMPLETED}, and only here. A confirmed deposit is money the user has
	 * sent that the broker has acknowledged and not yet cleared — real, and the whole reason cash
	 * totals are reported on two bases.
	 *
	 * <p>Not added to {@code COMPLETED} itself: that list gates trades and income, and a confirmed
	 * trade entering the FIFO ledger would put an unsettled fill into a realized total.
	 */
	private static final List<String> CASH_ADMITTED =
			Stream.concat(COMPLETED.stream(), Stream.of("confirmed")).toList();

	/** The statuses that say a booking will never happen; any other unknown one says nothing. */
	private static final List<String> CANCELLED =
			List.of("cancelled", "canceled", "rejected", "failed", "expired", "declined", "returned");

	/** The admitted terminal spellings, exposed so the enrichment work list can be pinned. */
	public static List<String> completedStatuses() {
		return COMPLETED;
	}

	private static final String[] ISIN = { "isin", "instrument.isin", "security.isin" };

	private static final String[] NAME = { "description", "name", "instrument.name" };

	private static final String[] QUANTITY = { "quantity", "shares", "units" };

	private static final String[] AMOUNT = { "amount", "total", "totalAmount", "netAmount" };

	private static final String[] WHEN =
		{ "last_event_datetime", "date", "executedAt", "timestamp", "tradeDate", "settlementDate" };

	private static final String[] SIDE = { "side", "direction", "type" };

	private static final String[] STATUS = { "status", "state" };

	private static final String[] TX_ID = { "id", "transactionId", "reference", "uuid" };

	// The cash discriminator, read only where SIDE resolved nothing. `type` deliberately absent:
	// it says CASH_TRANSACTION for every cash row, which names a class, not a kind.
	private static final String[] CASH_TYPE = { "cash_transaction_type", "cashTransactionType" };

	// A cash record's instrument, which is never under `isin` — that field is null on one.
	private static final String[] RELATED_ISIN = { "related_isin", "relatedIsin", "security.isin" };

	private static final String[] CURRENCY = { "currency" };
	private static final String[] SWAP_TYPE = { "non_trade_security_transaction_type" };

	// `result.cursor` is where this broker actually puts it, and it is listed first because every
	// other spelling is speculative. Its absence ended paging after page one silently: trades still
	// arrived and only the *oldest* went missing, surfacing as sales with no matching purchase.
	private static final String[] CURSOR = { "result.cursor", "cursor", "nextCursor",
		"paging.nextCursor", "pageInfo.endCursor", "next" };

	private static final int PAGE_SIZE = 100;

	/** A hard stop, not a tunable: no real history reaches it, a cursor loop would. */
	private static final int MAX_PAGES = 500;

	/** A sanity floor against zero or negative, not a policy — a window that small is a choice. */
	private static final Duration MIN_REFETCH_WINDOW = Duration.ofMinutes(1);

	public List<Trade> normalise(JsonNode raw) {
		List<ObservedTrade> trades = extract(raw);
		return sorted(trades);
	}

	/** Optional: absent in tests that only normalise, and switched off for fixture runs. */
	private TradeHistoryRepository history;

	/**
	 * The second sink. Optional the same way, and deliberately not a second sync: it is written at
	 * exactly the points the trade cache is, off exactly the pages the trade cache is written from,
	 * so the two can never disagree about which window was just read.
	 */
	private IncomeHistoryRepository income;

	/** Null until a database exists, exactly like {@link #income}. */
	private CashFlowHistoryRepository cash;

	private Duration historyMaxAge = Duration.ZERO;

	/** How far back stays the broker's on every sync, because settlement can still change it. */
	private Duration historyRefetchWindow = MIN_REFETCH_WINDOW;

	/** How much time must pass between deep reconciliations of the {@code historyMaxAge} window. */
	private Duration reconcileEvery = Duration.ZERO;

	/**
	 * Never defaulted here: production takes the shared UTC bean through {@link #cacheHistoryWith},
	 * and a clock built in this class would be a second one to keep in step with it.
	 *
	 * <p>Null until that call, which is safe because {@link #fetch} returns on the null history
	 * first — the two are set together and neither is read without the other.
	 */
	private Clock clock;

	/**
	 * The currency the account reports in, or null when nobody has said.
	 *
	 * <p>Null keeps every trade, which is what the normalising tests want and what an unconfigured
	 * run should do: refusing to total is a safety behaviour, not a default.
	 */
	private String accountCurrency;

	/** Names the currency the ledger may total in. Everything else is counted and left out. */
	public void reportInCurrency(String currency) {
		this.accountCurrency = currency;
	}

	/**
	 * Keeps completed history instead of re-reading it.
	 *
	 * <p>Optional in the way {@code MonitorScheduleService}'s journal is: unset, {@link #fetch} pages
	 * the whole history exactly as before, which is what the normalising tests want.
	 */
	public void cacheHistoryWith(TradeHistoryRepository history, Duration maxAge,
			Duration refetchWindow, Duration reconcileEvery, Clock clock) {
		this.history = history;
		this.historyMaxAge = maxAge;
		if (refetchWindow.compareTo(MIN_REFETCH_WINDOW) < 0) {
			log.warn("history-refetch-window {} is below the {} floor and is clamped to it — the "
					+ "startup summary reports the configured value, this is the one in force.",
					refetchWindow, MIN_REFETCH_WINDOW);
		}
		this.historyRefetchWindow = refetchWindow.compareTo(MIN_REFETCH_WINDOW) < 0
				? MIN_REFETCH_WINDOW : refetchWindow;
		this.reconcileEvery = reconcileEvery;
		this.clock = clock;
	}

	/**
	 * Stores the income the sync already receives.
	 *
	 * <p>Separate from {@link #cacheHistoryWith} so income can be off while trades are cached, and
	 * so the normalising tests keep a repository-free constructor. Unset, income is extracted and
	 * dropped — which is exactly what happened before this existed.
	 */
	public void cacheIncomeWith(IncomeHistoryRepository income) {
		this.income = income;
	}

	/**
	 * Switches cash caching on, the way {@link #cacheIncomeWith} does for income.
	 *
	 * <p>Separate so cash can be off while trades and income are cached, and absent until a
	 * database exists: the agent starts and reports without one.
	 */
	public void cacheCashFlowsWith(CashFlowHistoryRepository cash) {
		this.cash = cash;
	}

	/**
	 * The full history, from the cache where a window has closed and from the broker where it
	 * has not.
	 *
	 * <p>A closed window cannot change, so re-reading four years of it on every sync tick is pure
	 * cost — paging is the most expensive thing here precisely because it walks all of it.
	 *
	 * <p>{@code history-refetch-window} is always re-asked, sliding with the clock rather than
	 * anchored to a date — a trade still inside it can settle or change between two ticks.
	 *
	 * <p>The number of new trades does not matter either way. Paging stops on reaching a cached
	 * page rather than after a fixed count, so a hundred trades arriving between two ticks costs
	 * the pages they occupy and nothing more.
	 *
	 * <p>Fixture runs bypass it: a fixture is one recorded envelope per command, and trades
	 * derived from one must never outlive the run. No report calls this — see
	 * {@link #cachedForLedger}, which is what they read.
	 */
	public List<Trade> fetch(ScClient client) {
		if (Objects.isNull(this.history) || client.isOffline()) {
			return fetchPages(flags -> client.run("broker transactions", flags), client.isOffline());
		}

		Instant now = this.clock.instant();
		boolean cold = this.history.isEmpty();
		if (!cold && reconciliationOwed(now)) {
			// Not for new trades — the refetch window covers those. For a trade inside the deep
			// window corrected or retracted after it was cached, which that window alone would
			// never notice. Slice replace rather than a full wipe: older enrichment is permanent.
			return reconcile(client, now);
		}

		// A settlement window, not "yesterday": a trade settles after it executes and its status
		// decides whether the ledger counts it, so it can still change after the window closes.
		//
		// This far back from right now is the cut — a sliding instant, which is also what the
		// broker filters on, so what is asked for stays a constant size through the day.
		//
		// Off the instant, in UTC wall time — the same kind of thing as the broker's timestamps and
		// the cached executedAt, so all three compare.
		//
		// Read as LocalDateTime.now(clock) instead, the cut carried the clock's zone and came out an
		// offset away from the window configured: three hours asked the broker for one, and a trade
		// that reached the feed late was never cached.
		//
		// The clock bean is UTC, so this says the same thing twice on purpose. A window this class
		// cannot get wrong is worth more than one that is only right while its wiring is.
		LocalDateTime cutoff =
				LocalDateTime.ofInstant(now, ZoneOffset.UTC).minus(this.historyRefetchWindow);
		Harvest harvest = harvestSince(client, cold ? null : cutoff);
		List<ObservedTrade> fetched = harvest.trades();
		this.history.remove(harvest.cancelled());

		// Every observed trade is kept, not only what is already behind the cut — a warm tick's
		// own fetch never asks for anything earlier, so the old filter here meant nothing it
		// fetched ever got saved.
		//
		// cache() upserts by the broker's own transaction id, so writing the live window on every
		// tick is safe: a trade is saved the moment it is first observed settled, not whenever a
		// cold rebuild next happens to catch it.
		this.history.cache(fetched, now);
		cacheIncome(harvest.income(), now);
		cacheCashFlows(harvest.cashFlows(), now);

		if (cold) {
			// A cold rebuild saw the whole history, which covers the deep window and then some.
			this.history.stampReconciled(now);
			return sorted(fetched);
		}
		// One cut for both sides, so no trade can come from each. The window is the broker's;
		// everything before it is the cache's.
		List<ObservedTrade> all = new ArrayList<>(this.history.cachedBefore(cutoff));
		fetched.stream().filter(observed -> !observed.at().isBefore(cutoff)).forEach(all::add);
		// One sort for both sides, on the broker's own timestamp — the same order a full page-through
		// produces, which is what makes a warm tick answerable to a cold one.
		return sorted(all);
	}

	/** The cache plus its stored taxes, keyed by the very trade instances the list holds. */
	/**
	 * @param foreignCurrency trades left out because their currency is not the account's — counted
	 *     rather than summed, and never converted at a rate nobody supplied
	 */
	public record CachedLedger(List<Trade> trades, Map<Trade, BigDecimal> taxes,
			long foreignCurrency) {
	}

	/**
	 * What is already known, with no broker call, and each sale's stored tax alongside.
	 *
	 * <p>A report reads this; a scheduled sync is what calls {@link #fetch} to keep it current.
	 * The taxes are an identity map, because two real sales can agree on every field and only the
	 * instance ties a figure to its own trade.
	 *
	 * <p>Offline still goes through {@link #fetch}: a fixture is one recorded envelope, not a
	 * network call worth decoupling from the report that reads it, and caching is not wired up
	 * there in the first place.
	 */
	/** The client a fixture run reads recorded trades through; unset in production, where the store answers. */
	private volatile ScClient fixtureReader;

	public void readsFixturesWith(ScClient client) {
		this.fixtureReader = client;
	}

	/**
	 * The cached ledger, from the store. No broker call: a fixture run reads its recorded envelopes
	 * through the client it was given, and without a store or a client the ledger is empty.
	 */
	public CachedLedger cachedForLedger() {
		ScClient client = this.fixtureReader;
		if (Objects.isNull(client)) {
			return Objects.isNull(this.history) ? new CachedLedger(List.of(), Map.of(), 0) : cachedFromStore();
		}
		return cachedForLedger(client);
	}

	public CachedLedger cachedForLedger(ScClient client) {
		if (Objects.isNull(this.history) || client.isOffline()) {
			return new CachedLedger(fetch(client), Map.of(), 0);
		}
		return cachedFromStore();
	}

	private CachedLedger cachedFromStore() {
		List<ObservedTrade> all = this.history.all();
		// Excluded here rather than at the report, and before the FIFO matching rather than after:
		// a foreign sale paired against euro lots produces a plausible realized figure, and no
		// later filter can unpick which lot it consumed.
		List<ObservedTrade> observed = all.stream().filter(this::inAccountCurrency).toList();
		long foreign = all.size() - observed.size();
		Map<String, BigDecimal> byId = this.history.taxByTransaction();
		Map<Trade, BigDecimal> taxes = new IdentityHashMap<>();
		for (ObservedTrade one : observed) {
			BigDecimal tax = byId.get(one.txId());
			if (Objects.nonNull(tax)) {
				taxes.put(one.trade(), tax);
			}
		}
		return new CachedLedger(sorted(observed), taxes, foreign);
	}

	/**
	 * Whether this trade is in the currency the account reports in.
	 *
	 * <p>A trade with none stated counts as the account's: null means never observed — every row
	 * cached before the field was read carries it — and treating it as foreign would empty the
	 * ledger on the first run after an upgrade.
	 */
	private boolean inAccountCurrency(ObservedTrade observed) {
		return Objects.isNull(observed.currency())
				|| Objects.isNull(this.accountCurrency)
				|| observed.currency().equalsIgnoreCase(this.accountCurrency);
	}

	/** Whether trade history is being cached at all — false when {@code history-cache} is zero. */
	public boolean caching() {
		return Objects.nonNull(this.history);
	}

	/**
	 * Whether the broker says this trade is gone, asked before a stale row is deleted.
	 *
	 * <p>Only a definitive not-found counts. A failed check keeps the row, because it is evidence of
	 * nothing and a wrongly deleted trade can never be re-fetched. A rate limit or an ended session
	 * ends the pass: the next check would be refused alike, and the pass is still owed.
	 */
	private static boolean confirmedGone(ScClient client, String txId) {
		try {
			client.run("broker transaction details", Map.of("transaction_id", txId));
			return false;
		}
		catch (BrokerException.RateLimited | BrokerException.SessionExpired
				| BrokerException.NotAllowListed | BrokerException.NotInstalled ex) {
			throw ex;
		}
		catch (BrokerException.NotFound ex) {
			return true;
		}
		catch (RuntimeException ex) {
			log.warn("Could not confirm whether transaction {} was retracted ({}); keeping it.", txId,
					ex.getMessage());
			return false;
		}
	}

	/** Writes the cash movements this tick saw, when a store is wired to take them. */
	private void cacheCashFlows(List<ObservedCashFlow> observed, Instant now) {
		if (Objects.nonNull(this.cash)) {
			this.cash.cache(observed, now);
		}
	}

	/** Writes income when the sink is wired, and does nothing when it is not. */
	private void cacheIncome(List<ObservedIncome> observed, Instant now) {
		if (Objects.nonNull(this.income)) {
			this.income.cache(observed, now);
		}
	}

	/**
	 * Replaces the income slice, with the floor the trade path has for itself.
	 *
	 * <p>The trade guard above cannot cover this: an answer can carry trades and still be missing
	 * income — a fetch truncated after the pages the trades sat on — which reads as every
	 * distribution in the window being retracted at once.
	 *
	 * <p>The repository's own mass-delete refusal does not catch it either: income is sparse, and
	 * a window holding one record permits deleting that one.
	 *
	 * <p>Refusing costs a stale record until the next pass. Accepting costs the record, its
	 * enrichment, and the detail call that has to be spent again.
	 */
	private void replaceIncomeWindow(LocalDateTime from, List<ObservedIncome> window, Instant now,
			Predicate<String> gone) {
		if (Objects.isNull(this.income)) {
			return;
		}
		// What the window holds, not what the collection holds. Income arrives about twice a
		// month, so a deep window with none in it is ordinary, and judged against the whole
		// collection this refuses on every pass and warns daily on a healthy system.
		//
		// Both readings refuse when the window itself holds income, so the stored state is the
		// same either way — what this buys is that the warning means something when it appears.
		if (window.isEmpty() && this.income.countFrom(from) > 0) {
			log.warn("Income window replace refused: the broker returned no income for a window "
					+ "the cache holds; keeping it and retrying next pass.");
			return;
		}
		this.income.replaceWindow(from, window, now, gone);
	}

	/** Replaces the cash slice when the sink is wired, and does nothing when it is not. */
	private void replaceCashWindow(LocalDateTime from, List<ObservedCashFlow> window, Instant now,
			Predicate<String> gone) {
		if (Objects.nonNull(this.cash)) {
			this.cash.replaceWindow(from, window, now, gone);
		}
	}

	/**
	 * Gated on the stamp in the database, not a timer — the earnings sweep's pattern, for the
	 * earnings sweep's reasons: a timer restarts with the process, and a stamp ahead of now is
	 * untrustworthy, so reconciling — one bounded pass — is the safe reading of both.
	 */
	private boolean reconciliationOwed(Instant now) {
		// Zero is off outright, the reading history-cache gives it — and the opposite of what
		// the unguarded compare below would do, which is "always owed", a deep pass per tick.
		if (this.reconcileEvery.isZero() || this.reconcileEvery.isNegative()) {
			return false;
		}
		return this.history.lastReconciled()
				.map(last -> {
					Duration elapsed = Duration.between(last, now);
					return elapsed.isNegative() || elapsed.compareTo(this.reconcileEvery) >= 0;
				})
				.orElse(true);
	}

	/**
	 * The deep pass: re-fetch the whole {@code historyMaxAge} window and replace that slice
	 * of the cache, so corrections land and a retracted trade actually disappears.
	 *
	 * <p>Upserting alone keeps a ghost forever. Enrichment survives by id; everything older
	 * than the window is permanent.
	 */
	private List<Trade> reconcile(ScClient client, Instant now) {
		LocalDateTime deepCutoff =
				LocalDateTime.ofInstant(now, ZoneOffset.UTC).minus(this.historyMaxAge);
		// Trimmed here because the fromTime flag is advisory: ignored, the answer is the whole
		// history, and the replace below must never delete more than it re-inserts.
		Harvest harvest = harvestSince(client, deepCutoff);
		// First, so the guards below count only what the broker left unexplained.
		this.history.remove(harvest.cancelled());
		List<ObservedTrade> window = harvest.trades().stream()
				.filter(observed -> !observed.at().isBefore(deepCutoff))
				.toList();
		List<ObservedIncome> incomeWindow = harvest.income().stream()
				.filter(observed -> !observed.at().isBefore(deepCutoff))
				.toList();
		// The floor the warm path's empty-guard provides: a broker that answers nothing for a
		// window the cache holds is a broken answer, not thirty days of retractions. Keep the
		// cache, skip the stamp, and the next tick retries.
		if (window.isEmpty()
				&& this.history.all().size() > this.history.cachedBefore(deepCutoff).size()) {
			log.warn("Deep reconciliation refused: the broker returned no trades for a window "
					+ "the cache holds; keeping the cache and retrying next tick.");
			return sorted(this.history.all());
		}
		// A record merely missing from the list may sit on a lost page or carry a new date, and is kept.
		Predicate<String> gone = id -> confirmedGone(client, id);
		this.history.replaceWindow(deepCutoff, window, now, gone::test);
		replaceIncomeWindow(deepCutoff, incomeWindow, now, gone);
		// Replaced, not merely written. This path returns before the warm path's write, so a
		// deposit first observed on a reconcile tick was never stored at all — and a replace is
		// also the only thing that retracts a movement the broker has since cancelled.
		replaceCashWindow(deepCutoff, harvest.cashFlows().stream()
				.filter(observed -> !observed.at().isBefore(deepCutoff))
				.toList(), now, gone);
		this.history.stampReconciled(now);
		log.info("Deep reconciliation: replaced the window from {} with {} trade(s).",
				deepCutoff, window.size());

		List<ObservedTrade> all = new ArrayList<>(this.history.cachedBefore(deepCutoff));
		all.addAll(window);
		return sorted(all);
	}

	/**
	 * Income of exactly these kinds, asked of the broker rather than filtered here.
	 *
	 * <p>The one place a type filter is used. The sync does not need it — its unfiltered call
	 * already carries income — but a backfill reaching back years does: without the filter it would
	 * page the entire transaction history to find a few dozen records.
	 *
	 * <p>The same walk as every other fetch, so the cursor spelling, the exhaustion rule and the
	 * deduplication are the ones already proven.
	 */
	public List<ObservedIncome> incomeOfKinds(ScClient client, List<String> kinds) {
		return harvestPages(flags -> {
			flags.put("type_filter", kinds);
			return client.run("broker transactions", flags);
		}, client.isOffline()).income();
	}

	/**
	 * Cash movements of exactly these kinds, asked of the broker rather than filtered here.
	 *
	 * <p>The backfill's call, and the only other place a type filter is used. Without it the walk
	 * pages the whole transaction history to find a hundred-odd rows.
	 */
	public List<ObservedCashFlow> cashFlowsOfKinds(ScClient client, List<String> kinds) {
		return harvestPages(flags -> {
			flags.put("type_filter", kinds);
			return client.run("broker transactions", flags);
		}, client.isOffline()).cashFlows();
	}

	/** {@link #fetchSince}, keeping the income the same pages carried. */
	public Harvest harvestSince(ScClient client, LocalDateTime from) {
		String fromTime = Objects.isNull(from) ? null : from.toInstant(ZoneOffset.UTC).toString();
		return harvestPages(flags -> {
			if (Objects.nonNull(fromTime)) {
				flags.put("from_time", fromTime);
			}
			return client.run("broker transactions", flags);
		}, client.isOffline());
	}

	/**
	 * The full history, followed cursor by cursor.
	 *
	 * <p>One page is not the history: the FIFO ledger pairs each sale against the <em>oldest</em> still-open
	 * buys, which is what a single page cuts off — the sale then reports unmatched, or matches a newer lot
	 * and names the wrong purchase. Offline stops at one page; a fixture records one envelope per command.
	 */
	List<Trade> fetchPages(Function<Map<String, Object>, JsonNode> source, boolean offline) {
		return sorted(observedPages(source, offline));
	}

	/**
	 * Both streams from one walk: what the ledger consumes, and what the income cache stores.
	 *
	 * @param cancelled ids the broker itself listed as cancelled; an unknown status is not one
	 */
	record Harvest(List<ObservedTrade> trades, List<ObservedIncome> income,
			List<ObservedCashFlow> cashFlows, Set<String> cancelled) {
	}

	/** The same walk, stopping short of reducing each record to what the engine needs. */
	List<ObservedTrade> observedPages(Function<Map<String, Object>, JsonNode> source,
			boolean offline) {
		return harvestPages(source, offline).trades();
	}

	/**
	 * One walk, two streams.
	 *
	 * <p>Trades and income come out of the same pages because they came in on the same call — the
	 * request carries no type filter. A second walk for income would double the paging to sort rows
	 * that were already sorted here.
	 */
	Harvest harvestPages(Function<Map<String, Object>, JsonNode> source, boolean offline) {
		List<ObservedTrade> all = new ArrayList<>();
		List<ObservedIncome> allIncome = new ArrayList<>();
		List<ObservedCashFlow> allCash = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		Set<String> seenIncome = new HashSet<>();
		Set<String> seenCash = new HashSet<>();
		Set<String> cancelled = new HashSet<>();
		Map<String, JsonNode> swaps = new LinkedHashMap<>();
		String cursor = null;
		for (int page = 0; page < MAX_PAGES; page++) {
			Map<String, Object> flags = new LinkedHashMap<>();
			flags.put("page_size", PAGE_SIZE);
			if (Objects.nonNull(cursor)) {
				flags.put("cursor", cursor);
			}
			JsonNode raw = source.apply(flags);

			for (ObservedTrade extracted : extract(raw)) {
				// Deduplicated by transaction id: a server that echoes a page — same cursor, or
				// overlapping pages — must not multiply the ledger's totals. "?" means the feed
				// carried no id at all; those cannot be told apart and are all kept.
				if ("?".equals(extracted.txId()) || seen.add(extracted.txId())) {
					all.add(extracted);
				}
			}
			// The same guard on the same grounds: an echoed page must not double a distribution,
			// and a withheld total is reconciled against the broker's own display.
			for (ObservedIncome extracted : extractIncome(raw)) {
				if ("?".equals(extracted.txId()) || seenIncome.add(extracted.txId())) {
					allIncome.add(extracted);
				}
			}

			// And again for cash: a doubled deposit inflates the one figure it exists to state.
			for (ObservedCashFlow extracted : extractCashFlows(raw)) {
				if ("?".equals(extracted.txId()) || seenCash.add(extracted.txId())) {
					allCash.add(extracted);
				}
			}

			for (JsonNode record : items(raw)) {
				if (BrokerJson.isTrue(record, "is_cancellation", "isCancellation")
						|| CANCELLED.contains(lower(BrokerJson.text(record, STATUS)))) {
					Optional.ofNullable(BrokerJson.text(record, TX_ID)).ifPresent(cancelled::add);
				}
				else if (COMPLETED.contains(lower(BrokerJson.text(record, STATUS)))
						&& lower(BrokerJson.text(record, SWAP_TYPE)).startsWith("swap_")) {
					Optional.ofNullable(BrokerJson.text(record, TX_ID))
							.ifPresent(id -> swaps.put(id, record));
				}
			}

			String next = cursorOf(raw);
			// An unchanged cursor is a terminal page wearing a next-page sign. Following it
			// re-fetches the same page forever.
			//
			// An empty page with a FRESH cursor is followed: a filtered read can return one
			// mid-stream, and stopping there silently truncates everything older.
			//
			// Nothing else ends this loop early. Stopping on reaching data already held needs the
			// feed to be ordered, and it is not: that assumption cost 8 of 700 sales.
			if (Objects.isNull(next) || next.equals(cursor) || offline) {
				break;
			}
			cursor = next;
		}
		all.addAll(ipoBuys(swaps));
		return new Harvest(List.copyOf(all), List.copyOf(allIncome), List.copyOf(allCash),
				Set.copyOf(cancelled));
	}

	/**
	 * Shares bought at an IPO, which the feed books as a paid swap-in rather than a buy. The paid
	 * line carries a placeholder ISIN; a swap-out of it, whose id extends the id of the swap-in of the
	 * listed share, says where the shares went. Other swaps are corporate actions and stay out.
	 */
	private static List<ObservedTrade> ipoBuys(Map<String, JsonNode> swaps) {
		List<ObservedTrade> buys = new ArrayList<>();
		swaps.forEach((id, paid) -> {
			BigDecimal quantity = BrokerJson.decimal(paid, QUANTITY);
			BigDecimal amount = BrokerJson.decimal(paid, AMOUNT);
			String isin = BrokerJson.text(paid, ISIN);
			String rawWhen = BrokerJson.text(paid, WHEN);
			LocalDate when = dateOf(rawWhen);
			if (!id.startsWith("IPO_") || !isSwap(paid, "swap_in") || Objects.isNull(quantity)
					|| Objects.isNull(amount) || amount.signum() == 0 || Objects.isNull(isin)
					|| Objects.isNull(when)) {
				return;
			}
			JsonNode listed = listedAs(swaps, isin, quantity).orElse(paid);
			buys.add(new ObservedTrade(
					new Trade(when, BrokerJson.textOr(listed, ISIN, isin), BrokerJson.textOr(listed, NAME, isin),
							Trade.Kind.BUY, quantity, amount.abs().negate()),
					timestampOf(rawWhen, when), id, BrokerJson.textOr(paid, STATUS, "unknown"), false,
					BrokerJson.text(paid, CURRENCY)));
		});
		return buys;
	}

	private static Optional<JsonNode> listedAs(Map<String, JsonNode> swaps, String placeholder,
			BigDecimal quantity) {
		return swaps.entrySet().stream()
				.filter(out -> isSwap(out.getValue(), "swap_out") && sameShares(out.getValue(), quantity)
						&& placeholder.equals(BrokerJson.text(out.getValue(), ISIN)))
				.flatMap(out -> swaps.entrySet().stream()
						.filter(in -> isSwap(in.getValue(), "swap_in") && sameShares(in.getValue(), quantity)
								&& out.getKey().startsWith(in.getKey() + "_"))
						.map(Map.Entry::getValue))
				.findFirst();
	}

	private static boolean isSwap(JsonNode record, String type) {
		return type.equals(lower(BrokerJson.text(record, SWAP_TYPE)));
	}

	private static boolean sameShares(JsonNode record, BigDecimal quantity) {
		BigDecimal shares = BrokerJson.decimal(record, QUANTITY);
		return Objects.nonNull(shares) && shares.compareTo(quantity) == 0;
	}

	/**
	 * The cash movements on this page — deposits and withdrawals, which {@link #extractIncome}
	 * steps over.
	 *
	 * <p>Read from the same envelope, for the reason income is: the request carries no type filter,
	 * so these arrive whether or not anything wants them.
	 *
	 * <p>The amount keeps the broker's sign. A withdrawal arrives negative and stays negative, so a
	 * net is a sum rather than a subtraction somebody has to get the right way round.
	 */
	private static List<ObservedCashFlow> extractCashFlows(JsonNode raw) {
		List<ObservedCashFlow> movements = new ArrayList<>();

		for (JsonNode record : items(raw)) {
			if (BrokerJson.isTrue(record, "is_cancellation", "isCancellation")) {
				continue;
			}
			if (!CASH_ADMITTED.contains(lower(BrokerJson.text(record, STATUS)))) {
				continue;   // a booking that has not happened yet
			}
			if (Objects.nonNull(kindOf(lower(BrokerJson.text(record, SIDE))))) {
				continue;   // a trade; the trade path owns it
			}
			Optional<CashFlowKind> kind = CashFlowKind.of(BrokerJson.text(record, CASH_TYPE));
			if (kind.isEmpty()) {
				continue;   // income, fees, swaps — not money the user moved in or out
			}
			String rawWhen = BrokerJson.text(record, WHEN);
			LocalDate when = dateOf(rawWhen);
			BigDecimal amount = BrokerJson.decimal(record, AMOUNT);
			if (Objects.isNull(when) || Objects.isNull(amount)) {
				continue;
			}

			movements.add(new ObservedCashFlow(BrokerJson.textOr(record, TX_ID, "?"),
					timestampOf(rawWhen, when), kind.get(), BrokerJson.textOr(record, STATUS, "unknown"),
					BrokerJson.textOr(record, NAME, ""), BrokerJson.text(record, CURRENCY), amount));
		}
		return movements;
	}

	private static List<ObservedTrade> extract(JsonNode raw) {
		List<ObservedTrade> trades = new ArrayList<>();

		for (JsonNode record : items(raw)) {
			if (BrokerJson.isTrue(record, "is_cancellation", "isCancellation")) {
				continue;
			}
			if (!COMPLETED.contains(lower(BrokerJson.text(record, STATUS)))) {
				continue;   // a pending sale has not happened
			}
			Trade.Kind kind = kindOf(lower(BrokerJson.text(record, SIDE)));
			if (Objects.isNull(kind)) {
				continue;   // dividends, fees, transfers — no position opened or closed
			}
			String rawWhen = BrokerJson.text(record, WHEN);
			LocalDate when = dateOf(rawWhen);
			BigDecimal quantity = BrokerJson.decimal(record, QUANTITY);
			BigDecimal amount = BrokerJson.decimal(record, AMOUNT);
			String isin = BrokerJson.text(record, ISIN);

			if (Objects.isNull(when) || Objects.isNull(quantity) || Objects.isNull(amount)
					|| Objects.isNull(isin) || quantity.compareTo(BigDecimal.ZERO) == 0) {
				continue;
			}

			trades.add(new ObservedTrade(
					new Trade(when, isin, BrokerJson.textOr(record, NAME, isin), kind,
							quantity.abs(), amount),
					timestampOf(rawWhen, when), BrokerJson.textOr(record, TX_ID, "?"),
					BrokerJson.textOr(record, STATUS, "unknown"), false, BrokerJson.text(record, CURRENCY)));
		}
		return trades;
	}

	/**
	 * The income records on this page — the rows {@link #extract} steps over.
	 *
	 * <p>Read from the same envelope rather than a filtered call of its own: the request carries no
	 * type filter, so these arrive whether or not anything wants them, and asking again would buy
	 * data already in hand.
	 *
	 * <p>The discriminator is {@code cash_transaction_type}, consulted only after the trade side
	 * resolves to nothing. A record that yields a trade can therefore never also yield income.
	 */
	private static List<ObservedIncome> extractIncome(JsonNode raw) {
		List<ObservedIncome> income = new ArrayList<>();

		for (JsonNode record : items(raw)) {
			if (BrokerJson.isTrue(record, "is_cancellation", "isCancellation")) {
				continue;
			}
			if (!COMPLETED.contains(lower(BrokerJson.text(record, STATUS)))) {
				continue;   // a booking that has not happened yet
			}
			if (Objects.nonNull(kindOf(lower(BrokerJson.text(record, SIDE))))) {
				continue;   // a trade; the trade path owns it
			}
			Optional<IncomeKind> kind = IncomeKind.of(BrokerJson.text(record, CASH_TYPE));
			if (kind.isEmpty()) {
				continue;   // deposits, withdrawals, fees, transfers — cash movement, not income
			}
			String rawWhen = BrokerJson.text(record, WHEN);
			LocalDate when = dateOf(rawWhen);
			BigDecimal amount = BrokerJson.decimal(record, AMOUNT);
			if (Objects.isNull(when) || Objects.isNull(amount)) {
				continue;
			}

			// The instrument stays null where the broker gives none — interest names nothing, and
			// a guess would attribute income to a holding that never paid it.
			income.add(new ObservedIncome(BrokerJson.textOr(record, TX_ID, "?"), timestampOf(rawWhen, when),
					kind.get(), BrokerJson.textOr(record, STATUS, "unknown"), BrokerJson.text(record, RELATED_ISIN),
					BrokerJson.textOr(record, NAME, ""), BrokerJson.text(record, CURRENCY), amount));
		}
		return income;
	}

	/**
	 * Chronological by full timestamp, then transaction id. FIFO needs clock order for same-day trades: a
	 * same-day buy-then-sell returned sell-first pairs the sale against nothing — a phantom unmatched
	 * sale whose buy sits unspent. Date-only sorting left that to whatever order the broker returned.
	 */
	private static List<Trade> sorted(List<ObservedTrade> trades) {
		// Buys before sells on an exactly equal timestamp — two date-only records of a same-day
		// round trip both land on midnight, and breaking that tie by transaction id lets the sell
		// sort first, which FIFO reads as a sale with no lot to consume.
		return trades.stream()
				.sorted(Comparator.comparing(ObservedTrade::at)
						.thenComparing(observed -> observed.trade().kind() == Trade.Kind.SELL ? 1 : 0)
						.thenComparing(ObservedTrade::txId))
				.map(ObservedTrade::trade)
				.toList();
	}

	private static LocalDateTime timestampOf(String value, LocalDate when) {
		// Local, not instant: `when` is the record's own local date, and sorting by instant
		// while pairing by local date can invert a cross-day pair (a buy at 23:00-05:00 sorts
		// after a date-only sell dated the next day). One clock for both keeps FIFO coherent.
		if (StringUtils.hasText(value)) {
			try {
				return OffsetDateTime.parse(value).toLocalDateTime();
			}
			catch (DateTimeParseException ex) {
				// Fall through to the zone-less spelling.
			}
			try {
				return LocalDateTime.parse(value);
			}
			catch (DateTimeParseException ex) {
				// Date-only spellings fall through to midnight below.
			}
		}
		return when.atStartOfDay();
	}

	private static String cursorOf(JsonNode raw) {
		// Strings only: a `next: true` flag or a numeric page count is not a cursor, and passing
		// its rendering back as `--cursor true` would at best fail the call and at worst loop.
		JsonNode node = Objects.isNull(raw) ? null : BrokerJson.first(raw, CURSOR);
		if (Objects.isNull(node) || !node.isString()) {
			return null;
		}
		String cursor = node.asString();
		return StringUtils.hasText(cursor) ? cursor : null;
	}

	private static Trade.Kind kindOf(String side) {
		if (side.contains("buy")) {
			return Trade.Kind.BUY;
		}
		if (side.contains("sell")) {
			return Trade.Kind.SELL;
		}
		return null;
	}

	private static LocalDate dateOf(String value) {
		if (!StringUtils.hasText(value)) {
			return null;
		}
		try {
			return OffsetDateTime.parse(value).toLocalDate();
		}
		catch (DateTimeParseException ex) {
			try {
				return LocalDate.parse(value.substring(0, Math.min(10, value.length())));
			}
			catch (RuntimeException nested) {
				return null;   // an unreadable date is absent, never today
			}
		}
	}

	private static Iterable<JsonNode> items(JsonNode raw) {
		if (Objects.isNull(raw)) {
			return List.of();
		}
		if (raw.isArray()) {
			return raw;
		}
		for (String container : List.of("items", "transactions", "results", "data")) {
			JsonNode node = raw.get(container);
			if (Objects.nonNull(node) && node.isArray()) {
				return node;
			}
		}
		JsonNode result = raw.get("result");
		return Objects.isNull(result) ? List.of() : items(result);
	}

	private static String lower(String value) {
		return Objects.isNull(value) ? "" : value.toLowerCase(Locale.ROOT);
	}
}
