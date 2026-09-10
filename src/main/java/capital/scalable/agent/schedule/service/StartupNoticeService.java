package capital.scalable.agent.schedule.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.schedule.service.BackgroundStatusService.Component;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Says, once, that a deployment came up and what is working.
 *
 * <p>Prod profile alone: every other profile boots this application routinely, and a chat full of
 * start-up notices is a chat whose notices stop being read.
 */
@Slf4j
@Service
@Profile("prod")
@RequiredArgsConstructor
public class StartupNoticeService {

	private final BackgroundStatusService status;

	private final AlertDeliveryService delivery;

	private final SessionModeDetectorService modes;

	private final ScClient client;

	/**
	 * Returns the text as well as sending it, so a test can read what would arrive.
	 *
	 * <p>On ready rather than on construction: the chat poller starts in an {@code ApplicationRunner}, so
	 * before this event there is nothing to report about it. Never throws — a failure here would turn a
	 * deploy that could not announce itself into a deploy that did not happen.
	 */
	@EventListener(ApplicationReadyEvent.class)
	public String announce() {
		String text = compose(this.status.components(), sessionMode());
		AlertDeliveryService.Result result = this.delivery.notifyOperational(text);
		if (result.sent() == 0) {
			// Logged rather than retried. Nothing downstream depends on this message, and a deploy
			// that fails to announce itself must still be a deploy that started.
			log.info("Start-up notice was not delivered ({} failed); the server is up regardless.",
					result.failed());
		}
		return text;
	}

	/**
	 * Checked, never assumed — and the one broker read at start-up doubles as proof the CLI works at
	 * all. A check that throws reports UNKNOWN, because an unproven session is exactly that.
	 */
	private SessionMode sessionMode() {
		try {
			return this.modes.detect(this.client).session();
		}
		catch (RuntimeException ex) {
			log.warn("Session mode could not be determined at start-up: {}", ex.getMessage());
			return SessionMode.UNKNOWN;
		}
	}

	/** Public so the pushed-message inventory in {@code safety/} sends the real text, not a sample. */
	public static String compose(List<Component> components, SessionMode mode) {
		List<Component> down = components.stream().filter(c -> !c.isOperational()).toList();

		StringBuilder text = new StringBuilder(down.isEmpty()
				? "🚀 Agent deployed — all services operational"
				: "🚀 Agent deployed — %d of %d services need attention"
						.formatted(down.size(), components.size()));

		// The same stamp every brief and alert carries. A deploy notice asserting nothing about the
		// session would be the one message where READ-ONLY could be quietly assumed.
		text.append("\nSC SESSION ").append(stamp(mode)).append(" · AGENT MONITOR\n");

		components.forEach(component -> text
				.append('\n').append(component.isOperational() ? "✅ " : "⚠️ ")
				.append(component.name()).append(" — ")
				.append(component.isOperational() ? capability(component) : component.detail()));

		return text.toString();
	}

	/**
	 * What a working component means for the reader, rather than how it is configured — the status
	 * reading is for a model diagnosing a fault, this message is for a person on a phone. A broken
	 * component keeps its diagnostic, as does an unknown name, so one added later still appears.
	 */
	private static String capability(Component component) {
		return switch (component.name()) {
			case "monitor" -> "watching your holdings on schedule while the market is open";
			case "earnings" -> "you will get the digest when a holding reports";
			case "reports" -> "ask me for the portfolio, P&L or market brief";
			case "chat" -> "ask me anything here";
			case "market-data" -> "prices and earnings dates are available";
			case "power" -> "you will be told if this machine loses main power";
			default -> component.detail();
		};
	}

	/**
	 * The badge, from the one place that defines it.
	 *
	 * <p>This used to spell READ-ONLY itself and fall back to {@code name()} for everything else,
	 * so a deploy stamped NOT_LOGGED_IN where every brief and alert says NOT LOGGED IN — the
	 * comment above already claimed the two carried the same stamp.
	 */
	private static String stamp(SessionMode mode) {
		return mode.label();
	}
}
