package capital.scalable.agent.mcp;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.SessionTerminatorService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Service;

/**
 * Reading the session, and the one write that only ever reduces access.
 *
 * <p>Login and logout are deliberately asymmetric. Logging in grants access and does not exist
 * here at all. Logging out removes it, so it is permitted — but only when the user has actually
 * asked, never as cleanup, never on error, never on shutdown.
 *
 * <p>Exposing logout as a tool is a real change from the previous system, where it was a command the
 * user typed. A model can now reach it, so the confirmation parameter is not decoration: it is the
 * difference between "the user asked me to log out" and "this seemed tidy".
 *
 * <p>The description tells a caller it must come from the user, and {@code SessionToolsTest} pins that
 * an unconfirmed call does nothing.
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class SessionTools {

	private final ScClient client;

	private final SessionModeDetectorService modes;

	private final SessionTerminatorService terminator;

	/**
	 * @param mode READ-ONLY, READ-WRITE, UNKNOWN, NOT LOGGED IN, and so on — reported as
	 *     determined, never softened
	 * @param usable whether the account can be read at all, stated rather than left to be
	 *     inferred from {@code mode}
	 */
	public record SessionStatus(String mode, String subject, String detail, boolean readOnlyProven,
			boolean usable) {
	}

	/**
	 * Says outright whether the session works, as well as what it permits.
	 *
	 * <p>{@code usable} exists because the two questions were being confused. No {@code sc}
	 * command reports scope, so a healthy session answers READ-ONLY where the session file
	 * records the scope it was created with, and UNKNOWN where nothing declares one.
	 *
	 * <p>On 22.08.2026 a caller read exactly that as "no live session" and told the user to
	 * re-authenticate, while five broker reads were succeeding either side of it.
	 *
	 * <p>UNKNOWN is the ordinary healthy answer here, not a fault. Only NOT LOGGED IN, CLI NOT
	 * INSTALLED and NOT ALLOWLISTED mean the account cannot be reached.
	 */
	@McpTool(name = "broker_session_status",
			description = "The broker session's mode and who it belongs to. `usable` is the field "
					+ "that says whether the account can be read: true means it works. READ-ONLY "
					+ "means the session declared that scope when it was created and the CLI enforces "
					+ "it. Mode UNKNOWN with usable=true is equally NORMAL and healthy — no `sc` "
					+ "command reports scope, so nothing declared one. Do NOT read UNKNOWN, an empty "
					+ "subject, or readOnlyProven=false as a broken or expired session, and never "
					+ "tell the user to log in unless usable is false.")
	public SessionStatus getSessionStatus() {
		SessionModeDetectorService.Status status = this.modes.detect(this.client);
		return new SessionStatus(status.session().label(), status.subject(), status.detail(),
				status.session() == SessionMode.READ_ONLY, status.session().usable());
	}

	/** What a logout request did, or why it did nothing. */
	public record LogoutResult(boolean loggedOut, String message) {
	}

	@McpTool(name = "broker_session_end",
			description = "Ends the local broker session. Only ever call this when the user has "
					+ "explicitly asked to log out — never as cleanup, never after an error, never "
					+ "on your own initiative. Set confirmed=true only if the user actually said so.")
	public LogoutResult endBrokerSession(
			@McpToolParam(description = "True only when the user explicitly asked to log out",
					required = true) boolean confirmed) {
		if (!confirmed) {
			// Refusing here is the point: an unconfirmed call is exactly the "seemed tidy" case.
			// Logged rather than silently refused — a caller reaching for this uninvited is worth
			// knowing about, and the refusal never reaches the terminator that records the rest.
			log.warn("Refused an unconfirmed logout request.");
			return new LogoutResult(false, "Not logged out. This ends a session the user has to "
					+ "re-establish themselves, so it runs only on an explicit request.");
		}
		SessionTerminatorService.Outcome outcome = this.terminator.logout();
		// Whatever the outcome, the remembered mode may now describe a session that no longer
		// exists. Reporting a stale READ-ONLY is the one failure this tool must not cause.
		this.modes.invalidate();

		if (!outcome.succeeded() && !outcome.hadNoSession()) {
			// Reported as it happened. A failed logout that reads as a successful one is worse
			// than a plain error, because the user stops looking.
			return new LogoutResult(false, "Logout failed (exit " + outcome.exitCode() + "): "
					+ outcome.output());
		}
		if (outcome.hadNoSession()) {
			// The CLI exits 0 whether or not a session existed, so a clean exit alone does not
			// mean one was ended.
			return new LogoutResult(true, "No active session — nothing to end.");
		}
		return new LogoutResult(true, "Broker session ended. Re-establish it yourself with "
				+ "`sc login --local-read-only` when you next need it.");
	}
}
