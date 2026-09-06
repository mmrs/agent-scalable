package capital.scalable.agent.mcp;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;

import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.model.UsageSpend;
import capital.scalable.agent.usage.model.UsageTotals;
import capital.scalable.agent.usage.service.UsageRecorderService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.stereotype.Service;

/**
 * How much the agent has been doing.
 *
 * <p>Counts outbound calls by kind, so the cost of running the agent is visible rather than
 * inferred. Reports only what was actually recorded — a day with no calls reports zero rather than
 * being omitted, so an absent tally is distinguishable from a quiet one.
 */
@Service
public class UsageTools {

	private final UsageRecorderService recorder;

	/** Zoned to {@code localZone} on the way in: "today" has to mean the same day the recorder bucketed. */
	private final Clock clock;

	public UsageTools(UsageRecorderService recorder, Clock clock, ZoneId localZone) {
		this.recorder = recorder;
		this.clock = clock.withZone(localZone);
	}

	/**
	 * @param costUsd what the model calls cost, in dollars, as the CLI reported them. Zero means
	 *     no priced call was recorded today — never an estimate, and never a figure this server
	 *     computed from a rate card of its own.
	 * @param unpricedModelCalls how many of the model calls reported no price at all. A zero
	 *     cost beside a non-zero count is unknown spend, not free spend.
	 */
	public record UsageToday(String day, long brokerCalls, long modelCalls, long httpCalls,
			long total, long tokensIn, long tokensOut, long cacheReadTokens, long cacheWriteTokens,
			long thinkingTokens, double costUsd, long unpricedModelCalls) {
	}

	/**
	 * @param firstDay the oldest day still recorded, which is not the day the agent was first run:
	 *     the usage journal expires on the retention window, so this is the start of what is
	 *     <em>kept</em>. Null with a zero total means nothing is recorded at all.
	 */
	public record UsageAllTime(String firstDay, String lastDay, long brokerCalls, long modelCalls,
			long httpCalls, long total, long tokensIn, long tokensOut, long cacheReadTokens,
			long cacheWriteTokens, long thinkingTokens, double costUsd, long unpricedModelCalls) {
	}

	@McpTool(name = "usage_total",
			description = "Outbound calls and model spend summed over every day still recorded, with "
					+ "the first and last day it covers. Bounded by the usage journal's retention "
					+ "window, so it is the total since firstDay rather than since installation.")
	public UsageAllTime getUsageTotal() {
		UsageTotals totals = this.recorder.totals();
		UsageSpend spend = totals.spend();
		return new UsageAllTime(
				Objects.isNull(totals.firstDay()) ? "" : totals.firstDay().toString(),
				Objects.isNull(totals.lastDay()) ? "" : totals.lastDay().toString(),
				totals.cliCalls(), totals.apiCalls(), totals.httpCalls(), totals.total(),
				spend.tokensIn(), spend.tokensOut(), spend.cacheReadTokens(),
				spend.cacheWriteTokens(), spend.thinkingTokens(), spend.costUsd(),
				spend.unpricedModelCalls());
	}

	@McpTool(name = "usage_today",
			description = "Outbound calls made today, by kind: broker CLI, model, and other HTTP — "
					+ "plus what the model calls consumed in tokens and dollars.")
	public UsageToday getUsageToday() {
		LocalDate today = LocalDate.now(this.clock);
		UsageSpend spend = this.recorder.spendFor(today);
		return new UsageToday(today.toString(),
				this.recorder.countFor(today, UsageKind.CLI),
				this.recorder.countFor(today, UsageKind.API),
				this.recorder.countFor(today, UsageKind.HTTP),
				this.recorder.totalFor(today),
				spend.tokensIn(), spend.tokensOut(), spend.cacheReadTokens(),
				spend.cacheWriteTokens(), spend.thinkingTokens(), spend.costUsd(),
				spend.unpricedModelCalls());
	}
}
