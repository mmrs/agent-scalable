package capital.scalable.agent.mcp;

import lombok.RequiredArgsConstructor;

import java.util.Objects;
import capital.scalable.agent.ingest.service.SessionIngestService;
import capital.scalable.agent.broker.client.ScClient;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.stereotype.Service;

/**
 * The one sign-in the agent may start, and only because the user asked for it (rule 2).
 *
 * <p>Read-only, and finished by the user in a browser with their own credentials and MFA. The
 * agent only relays the link. Never granted to chat: {@code ChatCannotEndTheSessionTest} pins its
 * absence from every shipped allow-list.
 */
@RequiredArgsConstructor
@Service
public class SignInTools {

	private final ScClient client;

	/** Asked once the user has finished, so every reader sees the new session at once. */
	private final SessionIngestService session;

	@McpTool(name = "broker_sign_in_read_only",
			description = "Starts a READ-ONLY broker sign-in and returns the link and code the "
					+ "CLI prints. Call it ONLY when the user explicitly asks to log in, never "
					+ "unprompted and never to retry a failed read. Give the user the link exactly "
					+ "as returned: they finish it in their own browser with their own credentials "
					+ "and MFA. Never open or fill the page yourself. Afterwards, "
					+ "broker_session_status must say READ-ONLY.")
	public ScClient.SignInStart signInReadOnly() {
		return this.client.startReadOnlySignIn(end -> {
			if (!end.timedOut() && Objects.equals(end.exitCode(), 0)) {
				this.session.ingest();
			}
		});
	}
}
