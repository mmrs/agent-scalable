package capital.scalable.agent.schedule.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.chat.service.ChatHeaderService;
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

	/** The report column's narrowest width, which keeps the table inside a phone's. */
	private static final int REPORT_LABEL_WIDTH = 7;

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
		String text = compose(this.status.components(), sessionMode(), this.status.reportTimes());
		AlertDeliveryService.Result result = this.delivery.notifyOperationalHtml(text);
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
		return compose(components, mode, List.of());
	}

	/**
	 * Telegram HTML: a monospace table of what works, then what needs attention in full.
	 *
	 * <p>Only working rows go in the table. A broken one keeps its whole diagnostic below it, where
	 * a long reason can wrap without breaking the columns.
	 */
	public static String compose(List<Component> components, SessionMode mode,
			List<BackgroundStatusService.ReportTime> reportTimes) {
		List<Component> up = components.stream().filter(Component::isOperational).toList();
		List<Component> down = components.stream().filter(c -> !c.isOperational()).toList();

		StringBuilder text = new StringBuilder(down.isEmpty()
				? "🚀 Agent deployed — all services operational"
				: "🚀 Agent deployed — %d of %d services need attention"
						.formatted(down.size(), components.size()));

		// The line every chat reply opens with. A deploy notice asserting nothing about the session
		// would be the one message where READ-ONLY could be quietly assumed.
		text.append('\n').append(ChatHeaderService.modeLine(mode)).append('\n');

		if (!up.isEmpty()) {
			int width = up.stream().mapToInt(c -> label(c.name()).length()).max().orElse(0);
			String indent = " ".repeat(3 + width + 2);
			text.append("\n<pre>");
			for (Component component : up) {
				List<String> cells = cells(component, reportTimes);
				text.append("✅ ").append(escape(pad(label(component.name()), width))).append("  ")
						.append(escape(cells.getFirst()));
				cells.stream().skip(1).forEach(cell ->
						text.append('\n').append(indent).append(escape(cell)));
				text.append('\n');
			}
			text.setLength(text.length() - 1);
			text.append("</pre>");
		}
		down.forEach(component -> text.append("\n⚠️ ").append(escape(component.name()))
				.append(" — ").append(escape(component.detail())));
		return text.toString();
	}

	/**
	 * What a working component means for the reader, in a few words — the status reading is for a
	 * model diagnosing a fault, this table is for a person on a phone. An unknown name keeps its
	 * detail, so one added later still appears.
	 */
	private static List<String> cells(Component component,
			List<BackgroundStatusService.ReportTime> reportTimes) {
		return switch (component.name()) {
			case "monitor" -> List.of("watching your holdings");
			case "earnings" -> List.of("digest on report days");
			case "reports" -> reportTimes.isEmpty() ? List.of("ask me for any report")
					: java.util.stream.Stream.concat(
							reportTimes.stream().map(time -> pad(time.label(),
									labelWidth(reportTimes)) + time.time()),
							java.util.stream.Stream.of("or ask me any time")).toList();
			case "chat" -> List.of("ask me anything here");
			case "market-data" -> List.of("prices, earnings dates");
			case "trade-history" -> List.of("trade history current");
			case "reminders" -> List.of("your reminders are on");
			case "earnings-coverage" -> List.of("every name has a date");
			case "power" -> List.of("warns if power is lost");
			default -> List.of(component.detail());
		};
	}

	/** Short enough to keep the table inside a phone's width. */
	private static String label(String name) {
		return switch (name) {
			case "market-data" -> "prices";
			case "trade-history" -> "trades";
			case "earnings-coverage" -> "coverage";
			default -> name;
		};
	}

	/**
	 * Seven, or one past the longest label: a fixed seven ran "projection" into its time with no
	 * space between them.
	 */
	private static int labelWidth(List<BackgroundStatusService.ReportTime> reportTimes) {
		return Math.max(REPORT_LABEL_WIDTH, reportTimes.stream()
				.mapToInt(time -> time.label().length() + 1).max().orElse(0));
	}

	private static String pad(String text, int width) {
		return text.length() >= width ? text : text + " ".repeat(width - text.length());
	}

	/** Every figure and diagnostic is user data to Telegram's HTML parser — P&L included. */
	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}
