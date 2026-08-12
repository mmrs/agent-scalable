package capital.scalable.agent.mcp;

import java.time.Clock;
import java.time.LocalDate;

import capital.scalable.agent.usage.UsageRecorder;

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

	private final UsageRecorder recorder;

	private final Clock clock;

	public UsageTools(UsageRecorder recorder, Clock clock) {
		this.recorder = recorder;
		this.clock = clock;
	}

	/**
	 * @param costUsd what the model calls cost, in dollars, as the CLI reported them. Zero means
	 *     no priced call was recorded today — never an estimate, and never a figure this server
	 *     computed from a rate card of its own.
	 */
	public record UsageToday(String day, long brokerCalls, long modelCalls, long httpCalls,
			long total, long tokensIn, long tokensOut, long cacheReadTokens, long cacheWriteTokens,
			double costUsd) {
	}

	/**
	 * @param firstDay the oldest day still recorded, which is not the day the agent was first run:
	 *     the usage journal expires on the retention window, so this is the start of what is
	 *     <em>kept</em>. Null with a zero total means nothing is recorded at all.
	 */
	public record UsageAllTime(String firstDay, String lastDay, long brokerCalls, long modelCalls,
			long httpCalls, long total, long tokensIn, long tokensOut, long cacheReadTokens,
			long cacheWriteTokens, double costUsd) {
	}

	@McpTool(name = "get_usage_total",
			description = "Outbound calls and model spend summed over every day still recorded, with "
					+ "the first and last day it covers. Bounded by the usage journal's retention "
					+ "window, so it is the total since firstDay rather than since installation.")
	public UsageAllTime getUsageTotal() {
		UsageRecorder.Totals totals = this.recorder.totals();
		UsageRecorder.Spend spend = totals.spend();
		return new UsageAllTime(
				totals.firstDay() == null ? "" : totals.firstDay().toString(),
				totals.lastDay() == null ? "" : totals.lastDay().toString(),
				totals.cliCalls(), totals.apiCalls(), totals.httpCalls(), totals.total(),
				spend.tokensIn(), spend.tokensOut(), spend.cacheReadTokens(),
				spend.cacheWriteTokens(), spend.costUsd());
	}

	@McpTool(name = "get_usage_today",
			description = "Outbound calls made today, by kind: broker CLI, model, and other HTTP — "
					+ "plus what the model calls consumed in tokens and dollars.")
	public UsageToday getUsageToday() {
		LocalDate today = LocalDate.now(this.clock);
		UsageRecorder.Spend spend = this.recorder.spendFor(today);
		return new UsageToday(today.toString(),
				this.recorder.countFor(today, UsageRecorder.Kind.CLI),
				this.recorder.countFor(today, UsageRecorder.Kind.API),
				this.recorder.countFor(today, UsageRecorder.Kind.HTTP),
				this.recorder.totalFor(today),
				spend.tokensIn(), spend.tokensOut(), spend.cacheReadTokens(),
				spend.cacheWriteTokens(), spend.costUsd());
	}
}
