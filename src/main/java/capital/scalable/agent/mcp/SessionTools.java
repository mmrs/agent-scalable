package capital.scalable.agent.mcp;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.health.service.StoredSessionModeService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.stereotype.Service;

/**
 * Reading the session. Nothing here changes it.
 *
 * <p>Signing out exists as no tool. Signing in grants access, so the only tool for it,
 * {@link SignInTools}, starts a read-only sign-in that the user asked for and finishes themselves.
 *
 * <p>Signing out is the user's own terminal command for a related reason: a tool only the operator
 * may use would need the server to tell callers apart, while a tool nobody may use over MCP needs
 * nothing at all. Asked to log out, the agent prints the command.
 *
 * <p>{@code DeclaredToolsAreSafeTest} and {@code ChatCannotEndTheSessionTest} pin the absence.
 */
@RequiredArgsConstructor
@Service
public class SessionTools {

	private final StoredSessionModeService modes;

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
	 * <p>Without it a caller reads UNKNOWN as "no live session" and tells the user to
	 * re-authenticate while broker reads succeed either side of the check.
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
		var checked = this.modes.current();
		if (checked.isEmpty()) {
			return new SessionStatus(SessionMode.UNKNOWN.label(), null,
					"No session check has been stored yet.", false, SessionMode.UNKNOWN.usable());
		}
		StoredSessionModeService.Checked status = checked.get();
		return new SessionStatus(status.mode().label(), status.subject(),
				status.detail() + " (checked " + status.checkedAt() + ")",
				status.mode() == SessionMode.READ_ONLY, status.mode().usable());
	}
}
