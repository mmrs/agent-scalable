package capital.scalable.agent.mcp;

import java.util.List;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.schedule.service.BackgroundStatusService;
import capital.scalable.agent.schedule.service.BackgroundStatusService.Component;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.stereotype.Service;

/**
 * What the agent's background work is doing.
 *
 * <p>The previous system's `bot start` and `bot stop` managed operating-system processes: a cron entry,
 * a pidfile, a tracked PID. None of that exists now — the work runs inside this application, so it
 * starts and stops with it. This reports the parts rather than pretending processes are still managed.
 *
 * <p>Deliberately read-only. Offering start and stop here would recreate the lifecycle the
 * consolidation removed, and would let a model silence monitoring — which is a decision for
 * whoever runs the machine, through the supervisor, not through a tool.
 *
 * <p>The reading itself lives in {@link BackgroundStatusService}, which the notice sent on
 * deployment reads too. This class is the adapter and nothing more.
 */
@Service
@RequiredArgsConstructor
public class BotTools {

	private final BackgroundStatusService status;

	@McpTool(name = "get_background_status",
			description = "What the agent's background work is doing: the scheduled monitor, the "
					+ "earnings digest, report output, the chat poller, and market data. Read-only — "
					+ "these start and stop with the server, not through a tool.")
	public List<Component> getBackgroundStatus() {
		return this.status.components();
	}
}
