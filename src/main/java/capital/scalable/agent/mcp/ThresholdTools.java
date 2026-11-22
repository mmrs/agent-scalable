package capital.scalable.agent.mcp;

import java.math.BigDecimal;
import java.util.List;

import capital.scalable.agent.config.LiveSettings;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.stereotype.Service;

/**
 * The thresholds the engine judges against, as data.
 *
 * <p>Read-only and broker-free: it answers from configuration alone, so it is the one tool that
 * works with no session, no network and no database. That makes it the natural probe for whether
 * the MCP transport itself is healthy.
 *
 * <p>Every figure returned here comes from configuration, as last synced from the {@code settings}
 * collection: the same values the monitor and the brief judge by. Nothing is computed, and nothing
 * is defaulted — an absent threshold fails startup long before this is reachable.
 */
@Service
public class ThresholdTools {

	private final LiveSettings settings;

	public ThresholdTools(LiveSettings settings) {
		this.settings = settings;
	}

	@McpTool(name = "threshold_list",
			description = "The configured sell/buy thresholds and re-alert gates the verdict "
					+ "engine judges holdings against. Reads configuration only — no broker "
					+ "session required.")
	public Thresholds getThresholds() {
		var verdict = this.settings.verdict();
		var realert = verdict.realert();
		return new Thresholds(
				verdict.sellProfitPct(),
				verdict.buyDipPct(),
				verdict.minAbsGain(),
				new RealertGates(realert.sell().up(), realert.sell().down()),
				new RealertGates(realert.buy().up(), realert.buy().down()),
				realert.runResetRetracePct());
	}

	/**
	 * @param sellProfitPct up at least this percent against average cost → SELL
	 * @param buyDipPct down at least this percent against average cost → BUY
	 * @param minAbsGain a SELL worth less than this is not raised
	 * @param sell movement needed before an already-alerted SELL is raised again, rung by rung
	 * @param buy movement needed before an already-alerted BUY is raised again, rung by rung
	 * @param runResetRetracePct a streak ends when the reading gives back this percent of its travel
	 */
	public record Thresholds(
			BigDecimal sellProfitPct,
			BigDecimal buyDipPct,
			BigDecimal minAbsGain,
			RealertGates sell,
			RealertGates buy,
			BigDecimal runResetRetracePct) {
	}

	/**
	 * Re-alerting is movement-based, measured from the last alert fired — never time-based.
	 * Each list is a ladder: the rung is the count of consecutive same-direction alerts, and the
	 * last entry repeats forever.
	 */
	public record RealertGates(List<BigDecimal> up, List<BigDecimal> down) {
	}
}
