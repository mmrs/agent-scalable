package capital.scalable.agent.console.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.console.service.TelegramCodeHold.RefusedException;
import capital.scalable.agent.platform.service.ServiceRestartService;

/**
 * A restart of the agent from the console, held until the code sent to Telegram comes back.
 * Settings that apply at the next start need one.
 */
public class RestartRequestService {

	private final ServiceRestartService restarter;

	private final TelegramCodeHold codes;

	private final ActivityService activity;

	public RestartRequestService(ServiceRestartService restarter, TelegramCodeHold codes,
			ActivityService activity) {
		this.restarter = restarter;
		this.codes = codes;
		this.activity = activity;
	}

	/** Whether this process runs as the agent's systemd unit; a development run has none. */
	public boolean available() {
		return this.restarter.unit().isPresent();
	}

	/** Sends a code; nothing is sent where there is nothing to restart. */
	public Instant propose(String user) {
		if (!available()) {
			throw new RefusedException("This server does not run as the agent's service, so it cannot "
					+ "restart itself. Nothing was restarted.");
		}
		return this.codes.issue(user, RestartRequestService::telegramText);
	}

	/** When the code waiting for this user expires. */
	public Optional<Instant> pending(String user) {
		return this.codes.pending(user);
	}

	public void cancel(String user) {
		this.codes.cancel(user);
	}

	/**
	 * Queues the restart if the code matches in time; false for a wrong or late code. Throws
	 * {@link RefusedException} once the hour's wrong guesses are spent, or when systemd refuses
	 * the restart after the code was used.
	 */
	public boolean confirm(String user, String code) {
		if (!this.codes.claim(user, code)) {
			return false;
		}
		// Recorded first: once the restart is queued the stop can overtake anything after it.
		this.activity.record(Kind.RESTARTED, "Restarted the agent from the console", "you");
		if (!this.restarter.restart()) {
			this.activity.record(Kind.RESTARTED, "The console's restart was refused by systemd", "agent");
			throw new RefusedException("systemd did not take the restart, and the code is used up. The "
					+ "agent is still running; restart it from a terminal.");
		}
		return true;
	}

	/** The confirmation as Telegram shows it, so a code is never confirmed blind. */
	public static String telegramText(String code, Duration ttl) {
		return "🔁 Console restart of the agent\nCode: " + code + "\nWorks once, for "
				+ ttl.toMinutes() + " minutes. If you did not ask for it, ignore it and nothing restarts.";
	}
}
