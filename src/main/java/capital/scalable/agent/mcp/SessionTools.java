package capital.scalable.agent.mcp;

import capital.scalable.agent.broker.ScClient;
import capital.scalable.agent.broker.SessionTerminator;
import capital.scalable.agent.broker.SessionModeDetector;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;

/**
 * Reading the session, and the one write that only ever reduces access.
 *
 * <p>Login and logout are deliberately asymmetric. Logging in grants access and does not exist
 * here at all. Logging out removes it, so it is permitted — but only when the user has actually
 * asked, never as cleanup, never on error, never on shutdown.
 *
 * <p>Exposing logout as a tool is a real change from the previous system, where it was a command
 * the user typed. A model can now reach it, so the confirmation parameter is not decoration: it is
 * the difference between "the user asked me to log out" and "this seemed tidy". The description
 * tells a caller it must come from the user, and {@code SessionToolsTest} pins that an unconfirmed
 * call does nothing.
 */
public class SessionTools {

	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SessionTools.class);

	private final ScClient client;

	private final SessionModeDetector modes;

	private final SessionTerminator terminator;

	public SessionTools(ScClient client, SessionModeDetector modes, SessionTerminator terminator) {
		this.client = client;
		this.modes = modes;
		this.terminator = terminator;
	}

	/**
	 * @param mode READ-ONLY, READ-WRITE, UNKNOWN, NOT LOGGED IN, and so on — reported as
	 *     determined, never softened
	 */
	public record SessionStatus(String mode, String subject, String detail, boolean readOnlyProven) {
	}

	@McpTool(name = "get_session_status",
			description = "The broker session's mode and who it belongs to. Reports UNKNOWN when "
					+ "the CLI does not expose scope — read-only is never assumed.")
	public SessionStatus getSessionStatus() {
		SessionModeDetector.Status status = this.modes.detect(this.client);
		return new SessionStatus(status.session().label(), status.subject(), status.detail(),
				status.session() == capital.scalable.agent.broker.SessionMode.READ_ONLY);
	}

	/** What a logout request did, or why it did nothing. */
	public record LogoutResult(boolean loggedOut, String message) {
	}

	@McpTool(name = "end_broker_session",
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
		capital.scalable.agent.broker.SessionTerminator.Outcome outcome = this.terminator.logout();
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
