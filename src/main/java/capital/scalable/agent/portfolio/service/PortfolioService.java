package capital.scalable.agent.portfolio.service;

import capital.scalable.agent.portfolio.model.UnpricedHolding;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.engine.service.VerdictEngineService;
import capital.scalable.agent.health.service.StoredSessionModeService;
import capital.scalable.agent.portfolio.model.StoredSnapshot;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The portfolio as the agent understands it: the stored read, judged by the engine. It asks the
 * broker nothing; the ingest layer is what reads it.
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

		/** Null when it is not known: nothing is stored, or no holding carries a cost. */
		public BigDecimal unrealisedAbsolute() {
			return this.issues.contains(NOTHING_STORED) ? null : unrealizedOf(this.holdings);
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

		/**
		 * The verdict this text names: an exact ISIN, ticker or symbol first, whole words of a name only
		 * then, or "ARM" would answer for a company with "Pharma" in its name.
		 *
		 * @param symbol a verdict's market-data symbol, since most holdings come without a ticker
		 * @param symbolOfIsin the same for a holding without a price, which has no verdict
		 * @throws IllegalArgumentException when the words fit more than one holding
		 */
		public Optional<Verdict> find(String query, Function<Verdict, String> symbol, UnaryOperator<String> symbolOfIsin) {
			String needle = upper(query).strip();
			if (needle.isEmpty()) {
				return Optional.empty();
			}
			Optional<Verdict> exact = this.verdicts.stream()
					.filter(verdict -> Stream.of(upper(verdict.isin()), upper(verdict.ticker()), upper(symbol.apply(verdict)))
							.anyMatch(needle::equals))
					.findFirst();
			if (exact.isPresent()) {
				return exact;
			}
			List<UnpricedHolding> unpriced = UnpricedHolding.in(this.issues);
			if (unpriced.stream().anyMatch(held -> isExactly(held, needle, symbolOfIsin))) {
				return Optional.empty();   // held without a price: another holding's verdict is no answer
			}
			List<Verdict> named = this.verdicts.stream().filter(verdict -> hasWords(verdict.name(), needle)).toList();
			// "Siemens" is one holding though "Siemens Energy" has the word too.
			List<Verdict> whole = named.stream().filter(verdict -> upper(verdict.name()).strip().equals(needle)).toList();
			if (whole.size() == 1) {
				return Optional.of(whole.getFirst());
			}
			List<String> fits = Stream.concat(named.stream().map(verdict -> verdict.name() + " (" + verdict.isin() + ")"),
					unpriced.stream().filter(held -> hasWords(held.name(), needle))
							.map(held -> held.name() + " (" + held.isin() + ")")).toList();
			if (!named.isEmpty() && fits.size() > 1) {
				throw new IllegalArgumentException("'" + query + "' fits more than one holding: "
						+ String.join(", ", fits) + ". Ask again with the ISIN.");
			}
			return named.stream().findFirst();
		}

		/** Whether the broker named this instrument as a position without a price. */
		public boolean holdsUnpriced(String isin) {
			return UnpricedHolding.in(this.issues).stream().anyMatch(held -> held.isin().equals(isin));
		}

		/** Why there is no verdict for what this text names, where the reason is known; matched as {@link #find} does. */
		public Optional<String> whyNoVerdict(String query, UnaryOperator<String> symbolOfIsin) {
			if (this.issues.contains(NOTHING_STORED)) {
				return Optional.of(NOTHING_STORED);
			}
			String needle = upper(query).strip();
			if (needle.isEmpty()) {
				return Optional.empty();
			}
			List<UnpricedHolding> unpriced = UnpricedHolding.in(this.issues);
			return Stream.concat(
					unpriced.stream().filter(held -> isExactly(held, needle, symbolOfIsin)),
					unpriced.stream().filter(held -> hasWords(held.name(), needle)))
					.map(UnpricedHolding::issue).findFirst();
		}

		private static boolean isExactly(UnpricedHolding held, String needle, UnaryOperator<String> symbolOfIsin) {
			return Stream.of(held.isin(), held.name().strip(), symbolOfIsin.apply(held.isin()))
					.map(Snapshot::upper).anyMatch(needle::equals);
		}

		private static boolean hasWords(String name, String needle) {
			return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(needle) + "(?![\\p{L}\\p{N}])")
					.matcher(upper(name)).find();
		}

		private static String upper(String value) {
			return Objects.isNull(value) ? "" : value.toUpperCase(Locale.ROOT);
		}
	}

	private final SnapshotStoreService store;

	private final StoredSessionModeService modes;

	private final VerdictEngineService engine;

	/** Read at each verdict, so changed sell and buy lines apply to the next one. */
	private final Supplier<AgentProperties> properties;

	private final InstrumentSettings instruments;

	private final String currency;

	// Written out rather than generated: Lombok cannot put @Value on a parameter it creates.
	public PortfolioService(SnapshotStoreService store, StoredSessionModeService modes,
			VerdictEngineService engine, Supplier<AgentProperties> properties, InstrumentSettings instruments,
			@Value("${agent.currency:EUR}") String currency) {
		this.store = store;
		this.modes = modes;
		this.engine = engine;
		this.properties = properties;
		this.instruments = instruments;
		this.currency = currency;
	}

	/**
	 * Currency and the two modes, from what is stored.
	 *
	 * <p>The session mode is the last one checked, UNKNOWN when none was: no artifact may assert
	 * READ-ONLY without a check behind it.
	 */
	public Stamp stamp() {
		return new Stamp(this.modes.mode(), agentMode(), this.currency);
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
	 * The stored total (cash included), cash balance and open positions' unrealized P/L. Each
	 * figure the stored read lacks is null; with nothing stored, all of them are.
	 */
	public AccountTotals totals() {
		Stamp stamp = stamp();
		return this.store.latest()
				.map(stored -> new AccountTotals(stamp, stored.total(), stored.cash(),
						unrealizedOf(stored.holdings()), UnpricedHolding.in(stored.issues()).size()))
				.orElseGet(() -> new AccountTotals(stamp, null, null, null, null));
	}

	/** Zero with no positions, but null when there are some and none carries a cost. */
	private static BigDecimal unrealizedOf(List<Holding> holdings) {
		return holdings.stream()
				.map(Holding::unrealizedAbsolute)
				.filter(Objects::nonNull)
				.reduce(BigDecimal::add)
				.orElse(holdings.isEmpty() ? BigDecimal.ZERO : null);
	}

	/**
	 * @param unrealized the priced holdings' unrealized P/L, or null when holdings were not read
	 * @param unpriced holdings the broker named but gave no price for, or null likewise
	 */
	public record AccountTotals(Stamp stamp, BigDecimal total, BigDecimal cash,
			BigDecimal unrealized, Integer unpriced) {
	}

	/** What a reader is told when the ingest has stored nothing yet. */
	public static final String NOTHING_STORED = "No portfolio read has been stored yet.";

	/**
	 * The stored read with a verdict for each holding. Costs no broker call; verdicts are computed
	 * here from current overrides and thresholds, so a changed line applies without a new read.
	 */
	public Snapshot snapshot() {
		SessionMode mode = this.modes.mode();
		var stored = this.store.latest();
		if (stored.isEmpty()) {
			return new Snapshot(mode, agentMode(), this.currency, List.of(), List.of(), List.of(),
					List.of(NOTHING_STORED), null, null, 0, List.of());
		}
		StoredSnapshot read = stored.get();

		// Per-instrument overrides are applied here, not ignored: a muted holding still gets a
		// verdict but never alerts, and a holding may carry its own thresholds.
		List<Verdict> verdicts = this.engine.rank(read.holdings().stream()
				.map(holding -> {
					var overrides = this.instruments.forIsin(holding.isin());
					return this.engine.evaluate(holding,
							overrides.applyTo(this.properties.get().verdict()),
							overrides.isMuted(), overrides.note());
				})
				.toList());

		return new Snapshot(mode, agentMode(), read.currency(), verdicts, read.holdings(), read.watchlist(),
				read.issues(), read.total(), read.cash(), read.brokerCalls(), read.unpricedIsins());
	}

	/**
	 * Always MONITOR. The mode is reported rather than derived from a setting, because there is
	 * no code path in this application that could act on any other value.
	 */
	public static String agentMode() {
		return "MONITOR";
	}
}
