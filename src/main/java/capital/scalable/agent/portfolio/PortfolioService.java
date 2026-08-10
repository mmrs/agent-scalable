package capital.scalable.agent.portfolio;

import java.util.List;
import java.util.Optional;

import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.Normaliser;
import capital.scalable.agent.broker.ScClient;
import capital.scalable.agent.broker.SessionMode;
import capital.scalable.agent.broker.SessionModeDetector;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.engine.Holding;
import capital.scalable.agent.engine.Verdict;
import capital.scalable.agent.engine.VerdictEngine;

/**
 * The portfolio as the agent understands it: positions read from the broker, judged by the engine.
 *
 * <p>One path, used by every consumer — the MCP tools, the scheduled monitor, and the reports —
 * so a verdict cannot differ depending on who asked. The previous system guaranteed this by
 * everything calling the same script; here it is a single service.
 */
public class PortfolioService {

	/** Everything one read produced, including what could not be evaluated. */
	public record Snapshot(
			SessionMode sessionMode,
			String agentMode,
			String currency,
			List<Verdict> verdicts,
			List<Holding> holdings,
			List<capital.scalable.agent.engine.WatchItem> watchlist,
			List<String> issues,
			java.math.BigDecimal totalValue,
			java.math.BigDecimal cash,
			/** Broker reads this snapshot cost, which a brief states so the figure can be judged. */
			long brokerCalls) {

		/**
		 * Market value of the priced holdings alone, excluding cash.
		 *
		 * <p>{@code totalValue} is the broker's own figure and includes cash, which is what the
		 * previous system reports. This is offered alongside it because the two differ, and a
		 * reader comparing the headline against the rows beneath deserves to know which is which.
		 */
		public java.math.BigDecimal securitiesValue() {
			return sum(Holding::value);
		}

		public java.math.BigDecimal unrealisedAbsolute() {
			return sum(Holding::unrealizedAbsolute);
		}

		/** Null when nothing has a cost basis — a return on nothing is not a number. */
		public java.math.BigDecimal unrealisedPercent() {
			java.math.BigDecimal absolute = unrealisedAbsolute();
			java.math.BigDecimal cost = this.holdings.stream()
					.filter(holding -> holding.averageCost() != null && holding.quantity() != null)
					.map(holding -> holding.averageCost().multiply(holding.quantity()))
					.reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
			if (absolute == null || cost.compareTo(java.math.BigDecimal.ZERO) == 0) {
				return null;
			}
			return absolute.divide(cost, capital.scalable.agent.engine.Decimals.MATH)
					.multiply(new java.math.BigDecimal("100"));
		}

		/**
		 * The day's move across everything that reported a previous close, or null when nothing
		 * did.
		 *
		 * <p>Null and zero are different answers here and the distinction is the whole point. Zero
		 * would say the portfolio did not move today; null says the broker did not tell us — which
		 * is the actual situation on this account, where the field has been absent since 31 July.
		 * Summing over holdings that lack it and calling the result zero would print a confident
		 * "€0.00 today" on every brief.
		 */
		public java.math.BigDecimal dayChangeAbsolute() {
			List<Holding> movers = this.holdings.stream()
					.filter(holding -> holding.dayChangeAbsolute() != null)
					.toList();
			return movers.isEmpty() ? null : movers.stream()
					.map(Holding::dayChangeAbsolute)
					.reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
		}

		/** Measured against what the position opened at, not what it is worth now. */
		public java.math.BigDecimal dayChangePercent() {
			java.math.BigDecimal absolute = dayChangeAbsolute();
			if (absolute == null) {
				return null;
			}
			java.math.BigDecimal opening = this.holdings.stream()
					.filter(holding -> holding.previousClose() != null && holding.quantity() != null)
					.map(holding -> holding.previousClose().multiply(holding.quantity()))
					.reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
			if (opening.compareTo(java.math.BigDecimal.ZERO) == 0) {
				return null;
			}
			return absolute.divide(opening, capital.scalable.agent.engine.Decimals.MATH)
					.multiply(new java.math.BigDecimal("100"));
		}

		private java.math.BigDecimal sum(
				java.util.function.Function<Holding, java.math.BigDecimal> field) {
			return this.holdings.stream()
					.map(field)
					.filter(java.util.Objects::nonNull)
					.reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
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
			String needle = query == null ? "" : query.strip().toUpperCase(java.util.Locale.ROOT);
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
			return value == null ? "" : value.toUpperCase(java.util.Locale.ROOT);
		}
	}

	private final ScClient client;

	private final Normaliser normaliser;

	private final VerdictEngine engine;

	private final SessionModeDetector modes;

	private final AgentProperties properties;

	private final String currency;

	public PortfolioService(ScClient client, Normaliser normaliser, VerdictEngine engine,
			SessionModeDetector modes, AgentProperties properties, String currency) {
		this.client = client;
		this.normaliser = normaliser;
		this.engine = engine;
		this.modes = modes;
		this.properties = properties;
		this.currency = currency;
	}

	public Snapshot snapshot() {
		// Counted as a delta rather than assumed. The mode check may be served from cache and the
		// two optional reads may fail, so the number of calls a snapshot actually costs is a
		// range, not a constant — and a constant printed on a brief would be wrong exactly when
		// the reader most wants to know.
		long before = this.client.invocationCount();

		// Mode first: every artifact states it, and an unknown session must be reported as
		// unknown rather than quietly omitted when the rest of the read succeeds.
		SessionModeDetector.Status mode = this.modes.detect(this.client);

		Normaliser.Result positions = this.normaliser
				.normaliseHoldings(this.client.run("broker holdings"), this.currency);

		// Per-instrument overrides are applied here, not ignored: a muted holding still gets a
		// verdict but never alerts, and a holding may carry its own thresholds.
		List<Verdict> verdicts = this.engine.rank(positions.holdings().stream()
				.map(holding -> {
					var overrides = this.properties.instrumentFor(holding.isin());
					return this.engine.evaluate(holding,
							overrides.applyTo(this.properties.verdict()),
							overrides.isMuted(), overrides.note());
				})
				.toList());

		// The broker's own totals: its total includes cash, and the previous system reports it
		// that way. Recomputing from holdings would quietly publish a different number.
		//
		// Tolerated, as the reference implementation tolerates them. These two supply a headline
		// figure and a cash balance; the verdicts do not depend on either. Letting a failure here
		// propagate meant one flaky endpoint took down the whole snapshot, so a cycle produced no
		// verdicts at all because a cosmetic number could not be fetched. `decimalAt` already
		// returns null for a figure the broker omitted — this makes a call that failed reach the
		// same place, which is what it looks like to the user either way.
		JsonNode overview = optional("broker overview");
		JsonNode cashBreakdown = optional("broker cash-breakdown");

		// The watchlist is read too: these are instruments the user asked to be told about, and
		// a monitor that silently ignored them would drop a capability without any error.
		List<capital.scalable.agent.engine.WatchItem> watchlist = this.normaliser
				.normaliseWatchlist(this.client.run("broker watchlist"), this.currency);

		return new Snapshot(mode.session(), agentMode(), this.currency,
				verdicts, positions.holdings(), watchlist, positions.issues(),
				decimalAt(overview, "result", "valuation", "total"),
				decimalAt(cashBreakdown, "result", "cash_balance"),
				this.client.invocationCount() - before);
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
	private static java.math.BigDecimal decimalAt(JsonNode root, String... path) {
		JsonNode node = root;
		for (String segment : path) {
			if (node == null) {
				return null;
			}
			node = node.get(segment);
		}
		if (node == null || node.isNull() || !node.isNumber()) {
			return null;
		}
		return new java.math.BigDecimal(node.asText());
	}

	/**
	 * Always MONITOR. The mode is reported rather than derived from a setting, because there is
	 * no code path in this application that could act on any other value.
	 */
	private static String agentMode() {
		return "MONITOR";
	}
}
