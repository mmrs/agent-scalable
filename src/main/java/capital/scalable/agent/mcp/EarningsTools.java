package capital.scalable.agent.mcp;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import capital.scalable.agent.chat.AlertDelivery;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.market.FinanceClient;
import capital.scalable.agent.market.MarketDataException;
import capital.scalable.agent.portfolio.PortfolioService;
import capital.scalable.agent.schedule.EarningsDigest;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;

/**
 * Which held instruments report earnings on a given day.
 *
 * <p>Only instruments actually held are looked up, so the number of calls is bounded by the
 * portfolio rather than by a watchlist that can grow without limit — the market-data API is rate
 * limited and shared with the quote path.
 *
 * <p>Two distinctions the previous system was careful about and this keeps. A calendar date says a
 * report is <em>scheduled</em>; only an actual EPS figure says it happened. And the horizon —
 * today or tomorrow — is stated, so an early-warning entry never reads as something that has
 * already occurred.
 */
public class EarningsTools {

	private final PortfolioService portfolio;

	private final FinanceClient finance;

	private final Clock clock;

	private final AgentProperties properties;

	private final EarningsDigest digest;

	private final AlertDelivery delivery;

	public EarningsTools(PortfolioService portfolio, FinanceClient finance, Clock clock,
			AgentProperties properties, EarningsDigest digest, AlertDelivery delivery) {
		this.portfolio = portfolio;
		this.finance = finance;
		this.clock = clock;
		this.properties = properties;
		this.digest = digest;
		this.delivery = delivery;
	}

	/**
	 * @param reported false means scheduled but not yet out
	 * @param horizon "today" or "tomorrow", so an early warning is never read as history
	 */
	public record EarningsHit(String isin, String name, String ticker, String date,
			String horizon, boolean reported, String epsEstimate, String epsActual) {
	}

	public record EarningsReport(boolean available, String reason, List<EarningsHit> hits) {
	}

	@McpTool(name = "get_earnings_calendar",
			description = "Which of the currently held instruments report earnings today or "
					+ "tomorrow. Reports whether results are actually out, not merely scheduled. "
					+ "Requires a market-data API key; without one it says so and reports nothing.")
	public EarningsReport getEarningsCalendar(
			@McpToolParam(description = "Also check tomorrow, for an early warning",
					required = false) Boolean includeTomorrow) {

		if (!this.finance.isAvailable()) {
			// Unavailable is a state, not a failure: everything else keeps working.
			return new EarningsReport(false,
					"No market-data API key is configured, so earnings cannot be checked.",
					List.of());
		}

		LocalDate today = LocalDate.now(this.clock);
		List<LocalDate> days = Boolean.TRUE.equals(includeTomorrow)
				? List.of(today, today.plusDays(1))
				: List.of(today);

		List<EarningsHit> hits = new ArrayList<>();
		for (var verdict : this.portfolio.snapshot().verdicts()) {
			// The configured symbol wins over the broker ticker, which is absent for most
			// holdings — without this the calendar would silently return nothing at all.
			String symbol = this.properties.instrumentFor(verdict.isin()).symbolOr(verdict.ticker());
			if (symbol == null || symbol.isBlank()) {
				continue;   // no symbol to look up; skipped rather than guessed from the name
			}
			for (LocalDate day : days) {
				try {
					this.finance.earnings(symbol, day).ifPresent(entry -> hits.add(new EarningsHit(
							verdict.isin(), verdict.name(), symbol, day.toString(),
							day.equals(today) ? "today" : "tomorrow", entry.reported(),
							text(entry.epsEstimate()), text(entry.epsActual()))));
				}
				catch (MarketDataException ex) {
					// One instrument failing must not lose the rest of the calendar.
					continue;
				}
			}
		}
		return new EarningsReport(true, "ok", List.copyOf(hits));
	}

	/** What a pushed digest did. */
	public record DigestSent(String horizon, int reporting, int candidates, int sent, int failed,
			String reason) {
	}

	/**
	 * The manual counterpart to the schedule, as {@code run_monitor_cycle} is to the monitor.
	 *
	 * <p>Unlike {@code get_earnings_calendar} above, this <b>sends</b>: a card per reporter to the
	 * configured chat and the desktop. It exists because the schedule can only ever answer for the
	 * horizon the clock is currently in, and "what reports tomorrow?" is a question worth asking
	 * before 23:45.
	 */
	@McpTool(name = "send_earnings_digest",
			description = "Pushes the earnings digest to the configured chat now, for today or "
					+ "tomorrow. This SENDS messages — use get_earnings_calendar to read the same "
					+ "information without delivering anything.")
	public DigestSent sendEarningsDigest(
			@McpToolParam(description = "\"today\" or \"tomorrow\"", required = true)
			String horizon) {

		// Normalised rather than trusted: anything that is not "tomorrow" evaluates today, so a
		// misspelling delivers the conservative answer instead of silently checking the wrong day.
		String when = "tomorrow".equalsIgnoreCase(horizon == null ? "" : horizon.strip())
				? "tomorrow" : "today";

		EarningsDigest.Pass pass = this.digest.runOn(LocalDate.now(this.clock), when);
		AlertDelivery.Result result = this.delivery.deliverEarnings(pass.hits());
		return new DigestSent(pass.horizon(), pass.hits().size(), pass.candidates(),
				result.sent(), result.failed(), pass.reason());
	}

	private static String text(java.math.BigDecimal value) {
		return value == null ? null : value.toPlainString();
	}
}
