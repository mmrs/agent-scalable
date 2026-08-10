package capital.scalable.agent.mcp;

import java.time.Clock;
import java.time.LocalDate;

import capital.scalable.agent.usage.UsageRecorder;

import org.springframework.ai.mcp.annotation.McpTool;

/**
 * How much the agent has been doing.
 *
 * <p>Counts outbound calls by kind, so the cost of running the agent is visible rather than
 * inferred. Reports only what was actually recorded — a day with no calls reports zero rather than
 * being omitted, so an absent tally is distinguishable from a quiet one.
 */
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
