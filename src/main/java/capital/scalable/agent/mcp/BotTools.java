package capital.scalable.agent.mcp;

import java.util.List;

import capital.scalable.agent.chat.PollerSupervisor;
import capital.scalable.agent.chat.TelegramClient;
import capital.scalable.agent.market.FinanceClient;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.beans.factory.ObjectProvider;

/**
 * What the agent's background work is doing.
 *
 * <p>The previous system's `bot start` and `bot stop` managed operating-system processes: a cron
 * entry, a pidfile, a tracked PID. None of that exists now — the work runs inside this
 * application, so it starts when the application starts and stops when it stops. Asking "is the
 * bot running" has become asking "is the server running", and this reports the parts rather than
 * pretending there are still processes to manage.
 *
 * <p>Deliberately read-only. Offering start and stop here would recreate the lifecycle the
 * consolidation removed, and would let a model silence monitoring — which is a decision for
 * whoever runs the machine, through the supervisor, not through a tool.
 */
public class BotTools {

	/**
	 * @param configured whether it has what it needs to work at all
	 * @param detail why it is in this state, so "off" is never ambiguous
	 */
	public record Component(String name, boolean enabled, boolean configured, String detail) {
	}

	private final ObjectProvider<PollerSupervisor> chatPoller;

	private final TelegramClient telegram;

	private final FinanceClient finance;

	private final boolean monitorEnabled;

	public BotTools(ObjectProvider<PollerSupervisor> chatPoller, TelegramClient telegram,
			FinanceClient finance, boolean monitorEnabled) {
		this.chatPoller = chatPoller;
		this.telegram = telegram;
		this.finance = finance;
		this.monitorEnabled = monitorEnabled;
	}

	@McpTool(name = "get_background_status",
			description = "What the agent's background work is doing: the scheduled monitor, the "
					+ "chat poller, and market data. Read-only — these start and stop with the "
					+ "server, not through a tool.")
	public List<Component> getBackgroundStatus() {
		PollerSupervisor poller = this.chatPoller.getIfAvailable();

		return List.of(
				new Component("monitor", this.monitorEnabled, true,
						this.monitorEnabled
								? "runs on the configured interval during market hours"
								: "disabled by configuration; nothing else is affected"),
				new Component("chat", poller != null, this.telegram.isConfigured(),
						chatDetail(poller)),
				new Component("market-data", this.finance.isAvailable(), this.finance.isAvailable(),
						this.finance.isAvailable()
								? "an API key is configured"
								: "no API key, so earnings and quotes are unavailable"));
	}

	private String chatDetail(PollerSupervisor poller) {
		if (!this.telegram.isConfigured()) {
			return "no bot token, so the poller has nothing to listen with";
		}
		if (poller == null) {
			return "not started";
		}
		PollerSupervisor.Health health = poller.health();
		return health.isHealthy()
				? "healthy after %d cycle(s)".formatted(health.cycles())
				: "%d consecutive failure(s): %s".formatted(health.consecutiveFailures(),
						health.lastError());
	}
}
