package capital.scalable.agent.reports.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.reports.model.ReportFindings;

/**
 * Everything one portfolio brief renders from.
 *
 * <p>Assembled by the server, never by the caller. The caller supplies {@link ReportFindings} and
 * nothing else, so no figure in a report can originate outside the engine.
 *
 * @param sessionMode stamped on every artifact, and {@code UNKNOWN} is stamped as UNKNOWN — a
 *     report that claims READ-ONLY without proof is worse than one that admits it does not know
 * @param researchOmitted true when no findings were supplied, so the document can say so rather
 *     than leaving a silently empty section that reads as "no news"
 */
public record PortfolioReport(
		LocalDate date,
		String currency,
		SessionMode sessionMode,
		String agentMode,
		BigDecimal totalValue,
		BigDecimal cash,
		BigDecimal unrealisedAbsolute,
		BigDecimal unrealisedPercent,
		List<Verdict> actionable,
		List<Verdict> holdings,
		List<String> issues,
		ReportFindings findings,
		boolean researchOmitted,
		/**
		 * When the underlying reads were taken, and what they cost.
		 *
		 * <p>Stated on the brief because the date alone does not say how current it is: a brief
		 * generated at 09:00 and one at 17:30 carry the same date and describe different days.
		 * The call count is there for the same reason the usage tally exists — broker reads are
		 * the dominant cost of running this agent, and a figure nobody can see is a figure nobody
		 * manages.
		 */
		java.time.LocalTime generatedAt,
		long brokerCalls,
		/**
		 * Today's move, or null when the broker reported no previous close for anything.
		 *
		 * <p>Null is rendered as a dash rather than as zero. Nothing has recorded a previous close
		 * on this account since 31 July, so a dash is the honest reading and is what the previous
		 * system has been printing since.
		 */
		java.math.BigDecimal dayChangeAbsolute,
		java.math.BigDecimal dayChangePercent,
		/**
		 * Instruments watched but not held.
		 *
		 * <p>The brief listed these before the port and did not after, which is a capability
		 * disappearing rather than a layout difference: a watched name exists precisely because
		 * the user asked to be told about it, and a brief that silently drops the list answers a
		 * question nobody asked.
		 */
		List<capital.scalable.agent.engine.model.WatchItem> watchlist) {

	public PortfolioReport {
		actionable = List.copyOf(actionable);
		holdings = List.copyOf(holdings);
		issues = List.copyOf(issues);
		watchlist = watchlist == null ? List.of() : List.copyOf(watchlist);
	}

	public boolean hasWatchlist() {
		return !this.watchlist.isEmpty();
	}

	/**
	 * The watchlist ordered by today's move, weakest first, with the unreported at the end.
	 *
	 * <p>Same order the previous system used. Sorting here rather than in the template because a
	 * null day change has to sort last rather than as zero, and a template comparator that treats
	 * "not reported" as "did not move" would bury the names that actually fell.
	 */
	public List<capital.scalable.agent.engine.model.WatchItem> watchlistByDayChange() {
		List<capital.scalable.agent.engine.model.WatchItem> ordered =
				new java.util.ArrayList<>(this.watchlist);
		ordered.sort(java.util.Comparator
				.comparing((capital.scalable.agent.engine.model.WatchItem item) ->
						item.dayChangePercent() == null)
				.thenComparing(item -> item.dayChangePercent() == null ? BigDecimal.ZERO
						: item.dayChangePercent()));
		return List.copyOf(ordered);
	}

	/** The badge text, exactly as the detector determined it. */
	/**
	 * The currency as a sign where one is known, and as its code where it is not — the same rule
	 * the realized report applies, so the two pages spell money the same way.
	 */
	public String currencySign() {
		return switch (this.currency == null ? "" : this.currency.toUpperCase(java.util.Locale.ROOT)) {
			case "EUR" -> "€";
			case "USD" -> "$";
			case "GBP" -> "£";
			default -> this.currency;
		};
	}

	public String sessionBadge() {
		return this.sessionMode.label();
	}

	public boolean hasIssues() {
		return !this.issues.isEmpty();
	}

	public boolean hasActionable() {
		return !this.actionable.isEmpty();
	}

	/** Whether today's move can be stated at all. */
	/**
	 * Whether any holding carries a confirmed next-earnings date.
	 *
	 * <p>Asked before the calendar block is drawn, so a brief whose research found news but no
	 * dates does not print an empty heading — which reads as "nothing reports soon" rather than
	 * as "no date was confirmed".
	 */
	public boolean hasUpcomingEarnings() {
		return this.holdings.stream()
				.map(holding -> findingsFor(holding.isin()))
				.anyMatch(found -> found != null && found.nextEarnings() != null);
	}

	public boolean hasDayChange() {
		return this.dayChangeAbsolute != null;
	}

	/** "generated 16:17 · 4 CLI calls · 24 holdings" — the same line the previous system printed. */
	public String dateline() {
		return "generated %02d:%02d · %d CLI calls · %d holdings".formatted(
				this.generatedAt.getHour(), this.generatedAt.getMinute(), this.brokerCalls,
				this.holdings.size());
	}

	public ReportFindings.InstrumentFindings findingsFor(String isin) {
		return this.findings.forIsin(isin);
	}
}
