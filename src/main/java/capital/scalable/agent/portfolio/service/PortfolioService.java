package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.NormaliserService;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.VerdictEngineService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The portfolio as the agent understands it: positions read from the broker, judged by the engine.
 *
 * <p>One path, used by every consumer — the MCP tools, the scheduled monitor, and the reports —
 * so a verdict cannot differ depending on who asked. The previous system guaranteed this by
 * everything calling the same script; here it is a single service.
 */
@Service
public class PortfolioService {

	/** Everything one read produced, including what could not be evaluated. */
	public record Snapshot(
			SessionMode sessionMode,
			String agentMode,
			String currency,
			List<Verdict> verdicts,
			List<Holding> holdings,
			List<WatchItem> watchlist,
			List<String> issues,
			BigDecimal totalValue,
			BigDecimal cash,
			/** Broker reads this snapshot cost, which a brief states so the figure can be judged. */
			long brokerCalls,
			/** Named but unpriced in this read — seen, so pruning must not read them as removed. */
			List<String> unpricedIsins) {

		public Snapshot(SessionMode sessionMode, String agentMode, String currency,
				List<Verdict> verdicts, List<Holding> holdings, List<WatchItem> watchlist,
				List<String> issues, BigDecimal totalValue, BigDecimal cash, long brokerCalls) {
			this(sessionMode, agentMode, currency, verdicts, holdings, watchlist, issues,
					totalValue, cash, brokerCalls, List.of());
		}

		/**
		 * Market value of the priced holdings alone, excluding cash.
		 *
		 * <p>{@code totalValue} is the broker's own figure and includes cash, which is what the
		 * previous system reports. This is offered alongside it because the two differ, and a
		 * reader comparing the headline against the rows beneath deserves to know which is which.
		 */
		public BigDecimal securitiesValue() {
			return sum(Holding::value);
		}

		public BigDecimal unrealisedAbsolute() {
			return sum(Holding::unrealizedAbsolute);
		}

		/** Null when nothing has a cost basis — a return on nothing is not a number. */
		public BigDecimal unrealisedPercent() {
			BigDecimal absolute = unrealisedAbsolute();
			BigDecimal cost = this.holdings.stream()
					.filter(holding -> Objects.nonNull(holding.averageCost())
							&& Objects.nonNull(holding.quantity()))
					.map(holding -> holding.averageCost().multiply(holding.quantity()))
					.reduce(BigDecimal.ZERO, BigDecimal::add);
			if (Objects.isNull(absolute) || cost.compareTo(BigDecimal.ZERO) == 0) {
				return null;
			}
			return absolute.divide(cost, Decimals.MATH)
					.multiply(new BigDecimal("100"));
		}

		/**
		 * The day's move across everything that reported a previous close, or null when nothing
		 * did.
		 *
		 * <p>Null and zero are different answers here and the distinction is the whole point. Zero would say
		 * the portfolio did not move today; null says the broker did not tell us — the actual situation on
		 * this account since 31 July. Summing and calling it zero would print a confident "€0.00 today".
		 */
		public BigDecimal dayChangeAbsolute() {
			List<Holding> movers = this.holdings.stream()
					.filter(holding -> Objects.nonNull(holding.dayChangeAbsolute()))
					.toList();
			return movers.isEmpty() ? null : movers.stream()
					.map(Holding::dayChangeAbsolute)
					.reduce(BigDecimal.ZERO, BigDecimal::add);
		}

		/** Measured against what the position opened at, not what it is worth now. */
		public BigDecimal dayChangePercent() {
			BigDecimal absolute = dayChangeAbsolute();
			if (Objects.isNull(absolute)) {
				return null;
			}
			BigDecimal opening = this.holdings.stream()
					.filter(holding -> Objects.nonNull(holding.previousClose())
							&& Objects.nonNull(holding.quantity()))
					.map(holding -> holding.previousClose().multiply(holding.quantity()))
					.reduce(BigDecimal.ZERO, BigDecimal::add);
			if (opening.compareTo(BigDecimal.ZERO) == 0) {
				return null;
			}
			return absolute.divide(opening, Decimals.MATH)
					.multiply(new BigDecimal("100"));
		}

		private BigDecimal sum(
				Function<Holding, BigDecimal> field) {
			return this.holdings.stream()
					.map(field)
					.filter(Objects::nonNull)
					.reduce(BigDecimal.ZERO, BigDecimal::add);
		}

		public Snapshot {
			verdicts = List.copyOf(verdicts);
			holdings = List.copyOf(holdings);
			watchlist = List.copyOf(watchlist);
			issues = List.copyOf(issues);
		}

		/** Verdicts worth raising: actionable and not muted. */
		public List<Verdict> actionable() {
			return this.verdicts.stream().filter(Verdict::actionable).toList();
		}

		public Optional<Verdict> find(String query) {
			String needle = Objects.isNull(query) ? "" : query.strip().toUpperCase(Locale.ROOT);
			if (needle.isEmpty()) {
				return Optional.empty();
			}
			return this.verdicts.stream()
					.filter(verdict -> matches(verdict, needle))
					.findFirst();
		}

		private static boolean matches(Verdict verdict, String needle) {
			return needle.equals(upper(verdict.isin()))
					|| needle.equals(upper(verdict.ticker()))
					|| upper(verdict.name()).contains(needle);
		}

		private static String upper(String value) {
			return Objects.isNull(value) ? "" : value.toUpperCase(Locale.ROOT);
		}
	}

	private final ScClient client;

	private final NormaliserService normaliser;

	private final VerdictEngineService engine;

	private final SessionModeDetectorService modes;

	/** Read at each verdict, so changed sell and buy lines apply to the next one. */
	private final Supplier<AgentProperties> properties;

	private final InstrumentSettings instruments;

	private final String currency;

	private final Clock clock;

	/** A snapshot's own totals serve a caller this many monitor cycles after it was read. */
	private static final int SERVED_FOR_CYCLES = 2;

	/** The last snapshot's totals and when they were read; null until a snapshot has a total. */
	private volatile Kept kept;

	private record Kept(AccountTotals totals, Instant at) {
	}

	// Written out rather than generated: Lombok cannot put @Value on a parameter it creates.
	public PortfolioService(ScClient client, NormaliserService normaliser, VerdictEngineService engine,
			SessionModeDetectorService modes, Supplier<AgentProperties> properties, InstrumentSettings instruments,
			@Value("${agent.currency:EUR}") String currency, Clock clock) {
		this.client = client;
		this.normaliser = normaliser;
		this.engine = engine;
		this.modes = modes;
		this.properties = properties;
		this.instruments = instruments;
		this.currency = currency;
		this.clock = clock;
	}

	/**
	 * Currency and the two modes, with no position read at all.
	 *
	 * <p>What a report built entirely from the store needs. The realized ledger is FIFO over
	 * cached trades, so a full snapshot there spent four broker reads to obtain a configured
	 * constant and a badge.
	 *
	 * <p>The mode check is still made rather than assumed: no artifact may assert READ-ONLY
	 * without having looked. It is cached for {@code agent.broker.session-mode-ttl}, so the cost
	 * is at most one {@code whoami}.
	 */
	public Stamp stamp() {
		return new Stamp(this.modes.detect(this.client).session(), agentMode(), this.currency);
	}

	/**
	 * What every report states about itself, without what only some of them read.
	 *
	 * <p>No call count: a caller measures its own delta around everything it does, and a second
	 * count here would be added to that one by whoever trusted the name.
	 */
	public record Stamp(SessionMode sessionMode, String agentMode, String currency) {
	}

	/**
	 * The broker's own total (cash included), cash balance and open positions' unrealized P/L.
	 *
	 * <p>The monitor's own read when it is under two cycles old: the same three figures, already
	 * paid for, so a projection every few minutes adds no broker load while the monitor runs.
	 *
	 * <p>Otherwise three reads and the cached mode check. Each read that fails leaves its figure
	 * null; none of them costs the caller the others.
	 */
	public AccountTotals totals() {
		Kept recent = this.kept;
		if (Objects.nonNull(recent) && !recent.at().isBefore(this.clock.instant().minus(
				this.properties.get().monitor().interval().multipliedBy(SERVED_FOR_CYCLES)))) {
			return recent.totals();
		}
		Stamp stamp = stamp();
		BigDecimal total = decimalAt(optional("broker overview"), "result", "valuation", "total");
		BigDecimal cash = decimalAt(optional("broker cash-breakdown"), "result", "cash_balance");
		JsonNode holdings = optional("broker holdings");
		if (Objects.isNull(holdings)) {
			return new AccountTotals(stamp, total, cash, null, null);
		}
		NormaliserService.Result positions = this.normaliser.normaliseHoldings(holdings,
				this.currency);
		return new AccountTotals(stamp, total, cash, unrealizedOf(positions),
				positions.unpricedIsins().size());
	}

	private static BigDecimal unrealizedOf(NormaliserService.Result positions) {
		return positions.holdings().stream()
				.map(Holding::unrealizedAbsolute)
				.filter(Objects::nonNull)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/**
	 * @param unrealized the priced holdings' unrealized P/L, or null when holdings were not read
	 * @param unpriced holdings the broker named but gave no price for, or null likewise
	 */
	public record AccountTotals(Stamp stamp, BigDecimal total, BigDecimal cash,
			BigDecimal unrealized, Integer unpriced) {
	}

	public Snapshot snapshot() {
		// Counted as a delta rather than assumed. The mode check may be served from cache and the two
		// optional reads may fail, so what a snapshot actually costs is a range, not a constant — and a
		// constant printed on a brief would be wrong exactly when the reader most wants to know.
		long before = this.client.invocationCountOnThisThread();

		// Mode first: every artifact states it, and an unknown session must be reported as
		// unknown rather than quietly omitted when the rest of the read succeeds.
		SessionModeDetectorService.Status mode = this.modes.detect(this.client);

		NormaliserService.Result positions = this.normaliser
				.normaliseHoldings(this.client.run("broker holdings"), this.currency);

		// Per-instrument overrides are applied here, not ignored: a muted holding still gets a
		// verdict but never alerts, and a holding may carry its own thresholds.
		List<Verdict> verdicts = this.engine.rank(positions.holdings().stream()
				.map(holding -> {
					var overrides = this.instruments.forIsin(holding.isin());
					return this.engine.evaluate(holding,
							overrides.applyTo(this.properties.get().verdict()),
							overrides.isMuted(), overrides.note());
				})
				.toList());

		// The broker's own totals: its total includes cash, and the previous system reports it
		// that way. Recomputing from holdings would quietly publish a different number.
		//
		// Failures tolerated: these two supply a headline figure and a cash balance that no verdict
		// reads, and letting one propagate meant a flaky endpoint took down the whole snapshot. A
		// failed call lands where `decimalAt` already puts an omitted figure — null, either way.
		JsonNode overview = optional("broker overview");
		JsonNode cashBreakdown = optional("broker cash-breakdown");

		// The watchlist is read too: these are instruments the user asked to be told about, and
		// a monitor that silently ignored them would drop a capability without any error.
		NormaliserService.WatchResult watched = this.normaliser
				.watchlistOf(this.client.run("broker watchlist"), this.currency);
		List<WatchItem> watchlist = watched.items();

		// Every ISIN this read touched, so an instrument nothing knows about becomes a row somebody
		// can see. Holdings included, not only watched names: a holding with no market-data symbol is
		// invisible to earnings and news while the brief looks complete.
		//
		// With the broker's name, so a new row is named and one stored without a name gains it.
		Map<String, String> seen = new LinkedHashMap<>();
		positions.holdings().forEach(holding -> seen.putIfAbsent(holding.isin(), holding.name()));
		watchlist.forEach(item -> seen.putIfAbsent(item.isin(), item.name()));
		this.instruments.observe(seen);

		List<String> unpriced = new ArrayList<>(positions.unpricedIsins());
		unpriced.addAll(watched.unpricedIsins());
		BigDecimal total = decimalAt(overview, "result", "valuation", "total");
		BigDecimal cash = decimalAt(cashBreakdown, "result", "cash_balance");
		if (Objects.nonNull(total)) {
			this.kept = new Kept(new AccountTotals(new Stamp(mode.session(), agentMode(), this.currency),
					total, cash, unrealizedOf(positions), positions.unpricedIsins().size()),
					this.clock.instant());
		}
		return new Snapshot(mode.session(), agentMode(), this.currency,
				verdicts, positions.holdings(), watchlist, positions.issues(), total, cash,
				this.client.invocationCountOnThisThread() - before, List.copyOf(unpriced));
	}

	/**
	 * A read whose failure must not cost the caller its verdicts.
	 *
	 * <p>Only for calls nothing depends on. Holdings and the watchlist are deliberately not routed
	 * through this: a snapshot missing those is not a degraded answer but a wrong one, and the
	 * monitor would report an empty portfolio as though the positions had gone.
	 */
	private JsonNode optional(String command) {
		try {
			return this.client.run(command);
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	/** A figure the broker did not supply is null, never zero. */
	private static BigDecimal decimalAt(JsonNode root, String... path) {
		JsonNode node = root;
		for (String segment : path) {
			if (Objects.isNull(node)) {
				return null;
			}
			node = node.get(segment);
		}
		if (Objects.isNull(node) || node.isNull() || !node.isNumber()) {
			return null;
		}
		return new BigDecimal(node.asText());
	}

	/**
	 * Always MONITOR. The mode is reported rather than derived from a setting, because there is
	 * no code path in this application that could act on any other value.
	 */
	private static String agentMode() {
		return "MONITOR";
	}
}
