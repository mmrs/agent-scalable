package capital.scalable.agent.mcp;

import java.math.BigDecimal;

import capital.scalable.agent.config.AgentProperties;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.stereotype.Service;

/**
 * The thresholds the engine judges against, as data.
 *
 * <p>Read-only and broker-free: it answers from configuration alone, so it is the one tool that
 * works with no session, no network and no database. That makes it the natural probe for whether
 * the MCP transport itself is healthy.
 *
 * <p>Every figure returned here comes from {@code config/agent.toml}. Nothing is computed, and
 * nothing is defaulted — an absent threshold fails startup long before this is reachable.
 */
@Service
public class ThresholdTools {

	private final AgentProperties properties;

	public ThresholdTools(AgentProperties properties) {
		this.properties = properties;
	}

	@McpTool(name = "get_thresholds",
			description = "The configured sell/buy thresholds and re-alert gates the verdict "
					+ "engine judges holdings against. Reads configuration only — no broker "
					+ "session required.")
	public Thresholds getThresholds() {
		var verdict = this.properties.verdict();
		return new Thresholds(
				verdict.sellProfitPct(),
				verdict.buyDipPct(),
				verdict.minAbsGain(),
				new RealertGates(verdict.sellRealertUpPct(), verdict.sellRealertDownPct()),
				new RealertGates(verdict.buyRealertUpPct(), verdict.buyRealertDownPct()));
	}

	/**
	 * @param sellProfitPct up at least this percent against average cost → SELL
	 * @param buyDipPct down at least this percent against average cost → BUY
	 * @param minAbsGain a SELL worth less than this is not raised
	 * @param sell movement needed before an already-alerted SELL is raised again
	 * @param buy movement needed before an already-alerted BUY is raised again
	 */
	public record Thresholds(
			BigDecimal sellProfitPct,
			BigDecimal buyDipPct,
			BigDecimal minAbsGain,
			RealertGates sell,
			RealertGates buy) {
	}

	/** Re-alerting is movement-based, measured from the last alert fired — never time-based. */
	public record RealertGates(BigDecimal upPct, BigDecimal downPct) {
	}
}
