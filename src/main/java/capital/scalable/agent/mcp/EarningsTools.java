package capital.scalable.agent.mcp;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.market.exception.MarketDataException;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.schedule.service.EarningsDigestService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Which of the instruments you follow report earnings on a given day.
 *
 * <p>Holdings and, when {@code agent.earnings.watchlist} is on, watched names — the same set the
 * scheduled digest covers. Holdings-only bounded the market-data calls at the cost of a calendar
 * missing half the list; the rate limit belongs to {@code agent.market.min-request-interval} instead.
 *
 * <p>Two distinctions the previous system was careful about and this keeps. A calendar date says a
 * report is <em>scheduled</em>; only an actual EPS figure says it happened. And the horizon — today
 * or tomorrow — is stated, so an early-warning entry never reads as something that already occurred.
 */
@RequiredArgsConstructor
@Service
public class EarningsTools {

	private final PortfolioService portfolio;

	private final FinanceClient finance;

	private final Clock clock;

	private final ZoneId localZone;

	private final InstrumentSettings instruments;

	private final EarningsDigestService digest;

	private final AlertDeliveryService delivery;

	/** Bound separately from AgentProperties, and read here for the one flag: watchlist coverage. */
	private final EarningsProperties earnings;

	/** The user's today, not UTC's — a company reports on a civil date, and so does the digest. */
	private LocalDate today() {
		return LocalDate.now(this.clock.withZone(this.localZone));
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

	/** A holding or a watched name reduced to what the lookup needs, so one loop covers both. */
	private record Named(String isin, String name, String ticker) {
	}

	@McpTool(name = "get_earnings_calendar",
			description = "Which followed instruments report earnings today or tomorrow — holdings "
					+ "and, when watchlist coverage is enabled, watched names too. Reports whether "
					+ "results are actually out, not merely scheduled. Requires a market-data API "
					+ "key; without one it says so and reports nothing.")
	public EarningsReport getEarningsCalendar(
			@McpToolParam(description = "Also check tomorrow, for an early warning",
					required = false) Boolean includeTomorrow) {

		if (!this.finance.isAvailable()) {
			// Unavailable is a state, not a failure: everything else keeps working.
			return new EarningsReport(false,
					"No market-data API key is configured, so earnings cannot be checked.",
					List.of());
		}

		LocalDate today = today();
		List<LocalDate> days = Boolean.TRUE.equals(includeTomorrow)
				? List.of(today, today.plusDays(1))
				: List.of(today);

		// Holdings and, when configured, watchlist names — the same set the scheduled digest covers. They
		// answer the same question and disagreeing is the failure: this reported only GoPro on a day a
		// watchlist name was also reporting, with nothing saying half the list had not been looked at.
		var snapshot = this.portfolio.snapshot();
		List<Named> candidates = new ArrayList<>();
		for (var verdict : snapshot.verdicts()) {
			candidates.add(new Named(verdict.isin(), verdict.name(), verdict.ticker()));
		}
		if (this.earnings.includesWatchlist()) {
			for (var watched : snapshot.watchlist()) {
				candidates.add(new Named(watched.isin(), watched.name(), watched.ticker()));
			}
		}

		List<EarningsHit> hits = new ArrayList<>();
		for (Named verdict : candidates) {
			// The configured symbol wins over the broker ticker, which is absent for most
			// holdings — without this the calendar would silently return nothing at all.
			String symbol = this.instruments.forIsin(verdict.isin()).symbolOr(verdict.ticker());
			if (!StringUtils.hasText(symbol)) {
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
	 * configured chat and the desktop. It exists because the schedule can only answer for the horizon the
	 * clock is currently in, and "what reports tomorrow?" is worth asking before 23:45.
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
		String when = "tomorrow".equalsIgnoreCase(Objects.isNull(horizon) ? "" : horizon.strip())
				? "tomorrow" : "today";

		EarningsDigestService.Pass pass = this.digest.runOn(today(), when);
		// An empty pass still sends, matching the schedule: asking for the digest and getting no
		// message back is the same ambiguity as a silent slot.
		AlertDeliveryService.Result result = pass.hits().isEmpty()
				? this.delivery.deliverNoEarnings(pass.horizon(), pass.candidates())
				: this.delivery.deliverEarnings(pass.hits());
		return new DigestSent(pass.horizon(), pass.hits().size(), pass.candidates(),
				result.sent(), result.failed(), pass.reason());
	}

	private static String text(BigDecimal value) {
		return Objects.isNull(value) ? null : value.toPlainString();
	}
}
