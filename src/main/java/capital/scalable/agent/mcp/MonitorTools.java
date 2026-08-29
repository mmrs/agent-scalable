package capital.scalable.agent.mcp;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.schedule.service.MonitorCycleService;
import capital.scalable.agent.schedule.service.MonitorScheduleService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Running one monitoring cycle on demand.
 *
 * <p>The schedule runs this by itself; the tool exists so a cycle can be triggered and its result
 * inspected without waiting for the next interval. It runs the same code path, so a manual cycle
 * cannot behave differently from a scheduled one — the property that made `./sc-agent monitor` useful.
 */
/*
 * The condition travels with the class, not with a bean method: this tool is built from
 * MonitorScheduleService, which exists only when the monitor is enabled. Unconditional, it would
 * fail to resolve that dependency and take the whole context down wherever monitoring is off.
 */
@Service
@ConditionalOnProperty(name = "agent.monitor.enabled", havingValue = "true",
		matchIfMissing = true)
@RequiredArgsConstructor
public class MonitorTools {

	private final MonitorScheduleService schedule;

	private final PortfolioService portfolio;

	private final AlertDeliveryService delivery;

	/**
	 * @param missed cycles that should have run and did not, detected by comparing the last
	 *     recorded run against now
	 */
	public record CycleResult(boolean ran, String reason, int evaluated, int alerted, long missed) {
	}

	@McpTool(name = "monitor_run_cycle",
			description = "Runs one monitoring cycle now: reads holdings, computes verdicts, and "
					+ "alerts only on what has moved since the last alert. Outside market hours it "
					+ "skips and says why, unless force is set.")
	public CycleResult runMonitorCycle(
			@McpToolParam(description = "Run even outside market hours", required = false)
			Boolean force) {
		MonitorCycleService.Outcome outcome = this.schedule.runOnce(Boolean.TRUE.equals(force));
		return new CycleResult(outcome.ran(), outcome.reason(), outcome.evaluated(),
				outcome.alerted(), outcome.missed());
	}

	/** Which holding was used, and what became of the message. */
	public record SampleAlert(String isin, String name, String action, String reading, int sent,
			int failed, String reason) {
	}

	/**
	 * One alert, delivered on demand, to see what the channels actually produce.
	 *
	 * <p>The figures are a holding's real current reading rather than a fabricated one — a sample
	 * built from invented numbers would prove the formatting and lie about everything else, and
	 * would be the one message on the phone that cannot be trusted.
	 *
	 * <p>It records no alert state, which is what separates it from {@code monitor_run_cycle}. A forced
	 * cycle delivers every holding that has moved <em>and commits that it has spoken</em>, so using one to
	 * check formatting spends the real alerts: the next genuine cycle would find nothing new to say.
	 */
	@McpTool(name = "monitor_sample_alert",
			description = "Sends ONE verdict alert to the configured chat, built from a holding's "
					+ "real current reading, to check delivery and formatting end to end. Records "
					+ "no alert state, so it never suppresses a real alert. Use monitor_run_cycle "
					+ "to alert on everything that has actually moved.")
	public SampleAlert sendSampleAlert(
			@McpToolParam(description = "ISIN of the holding to use; omitted picks one that is "
					+ "currently actionable", required = false) String isin,
			@McpToolParam(description = "The reading this holding had when it last alerted, which "
					+ "adds the \"moved N pts since\" line. No cycle has run yet, so there is no "
					+ "real value to read — supplying one makes the card partly synthetic and it "
					+ "is marked as a sample.", required = false) String previousPercent,
			@McpToolParam(description = "\"high\" or \"low\" to show the new-extreme marker",
					required = false) String extreme) {

		var snapshot = this.portfolio.snapshot();
		var chosen = snapshot.verdicts().stream()
				.filter(verdict -> !StringUtils.hasText(isin) || isin.equals(verdict.isin()))
				.filter(verdict -> StringUtils.hasText(isin) || verdict.actionable())
				.findFirst()
				.orElse(null);
		if (Objects.isNull(chosen)) {
			return new SampleAlert(null, null, null, null, 0, 0,
					!StringUtils.hasText(isin)
							? "No holding is currently actionable, so there is no real reading to "
									+ "send. Name an ISIN to use a specific holding."
							: "No holding with that ISIN is held.");
		}

		BigDecimal previous = null;
		if (StringUtils.hasText(previousPercent)) {
			try {
				previous = new BigDecimal(previousPercent.strip().replace("%", ""));
			}
			catch (NumberFormatException ex) {
				return new SampleAlert(chosen.isin(), chosen.name(), chosen.action().name(), null,
						0, 0, "previousPercent is not a number: " + previousPercent);
			}
		}
		var result = this.delivery.deliverSample(chosen, previous,
				"high".equalsIgnoreCase(extreme), "low".equalsIgnoreCase(extreme));
		return new SampleAlert(chosen.isin(), chosen.name(), chosen.action().name(),
				Objects.isNull(chosen.profitLossPercent()) ? null
						: chosen.profitLossPercent().setScale(2, RoundingMode.HALF_UP)
								.toPlainString() + "%",
				result.sent(), result.failed(), "ok");
	}
}
