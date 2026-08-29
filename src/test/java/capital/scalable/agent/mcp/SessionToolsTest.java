package capital.scalable.agent.mcp;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.SessionTerminatorService;
import capital.scalable.agent.usage.service.UsageRecorderService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The confirmation on {@code broker_session_end} actually refuses.
 *
 * <p>{@link SessionTools} has always claimed this class pinned the behaviour. It did not exist —
 * found by calling the running server's {@code tools/list}, seeing logout on the advertised
 * surface, and going to read the test that was said to constrain it.
 *
 * <p>The refusal was implemented correctly the whole time; nothing would have noticed if it
 * stopped being.
 *
 * <p>It matters more here than on the other tools. Everything else this server exposes is
 * read-only, so the worst a wrong call does is waste a broker request; this one ends a session the
 * user must re-establish by hand.
 *
 * <p>The project's rules permit it only on an explicit request — never as cleanup, never after an
 * error, never on the agent's own initiative. A model deciding a logout "seemed tidy" is precisely
 * the case the flag exists to stop.
 */
class SessionToolsTest {

	/** Counts logouts instead of performing one; no subprocess is ever created. */
	private static final class CountingTerminator extends SessionTerminatorService {

		private final AtomicInteger calls = new AtomicInteger();

		CountingTerminator() {
			super("sc", Duration.ofSeconds(1),
					UsageRecorderService.inMemory(Clock.systemUTC()));
		}

		@Override
		public Outcome logout() {
			this.calls.incrementAndGet();
			return new Outcome("session ended", 0);
		}
	}

	private static SessionTools toolsWith(CountingTerminator terminator) {
		// Null collaborators are deliberate: reaching either one would mean logout consulted the
		// broker, which it must not.
		return new SessionTools(null, new SessionModeDetectorService(), terminator);
	}

	@Test
	@DisplayName("an unconfirmed logout does not log out")
	void unconfirmedLogoutDoesNothing() {
		CountingTerminator terminator = new CountingTerminator();

		SessionTools.LogoutResult result = toolsWith(terminator).endBrokerSession(false);

		assertThat(terminator.calls).hasValue(0);
		assertThat(result.loggedOut()).isFalse();
	}

	@Test
	@DisplayName("...and says why, rather than failing silently")
	void unconfirmedLogoutExplainsItself() {
		// A silent no-op reads as a bug and invites a retry with confirmed=true.
		SessionTools.LogoutResult result = toolsWith(new CountingTerminator()).endBrokerSession(false);

		assertThat(result.message()).contains("explicit request");
	}

	@Test
	@DisplayName("a confirmed logout does log out")
	void confirmedLogoutProceeds() {
		// The other half: a guard that refuses everything is not a guard, it is a broken tool.
		CountingTerminator terminator = new CountingTerminator();

		SessionTools.LogoutResult result = toolsWith(terminator).endBrokerSession(true);

		assertThat(terminator.calls).hasValue(1);
		assertThat(result.loggedOut()).isTrue();
	}

	/** A terminator whose exit code and output the test dictates. */
	private static SessionTools toolsReporting(String output, int exitCode) {
		return new SessionTools(null, new SessionModeDetectorService(), new SessionTerminatorService("sc", Duration.ofSeconds(1), UsageRecorderService.inMemory(Clock.systemUTC())) {
			@Override
			public Outcome logout() {
				return new Outcome(output, exitCode);
			}
		});
	}

	@Test
	@DisplayName("a failed logout is reported as a failure, not as a session ended")
	void failedLogoutIsNotReportedAsSuccess() {
		// The port discarded the exit code and always answered "Broker session ended". A user told
		// their session is closed stops looking, so a wrong success here is worse than an error.
		SessionTools.LogoutResult result =
				toolsReporting("could not reach the keychain", 3).endBrokerSession(true);

		assertThat(result.loggedOut()).isFalse();
		assertThat(result.message()).contains("failed").contains("3");
	}

	@Test
	@DisplayName("no session to end is a success, and says so rather than claiming one ended")
	void noSessionIsNotReportedAsEnded() {
		// The CLI exits 0 whether or not a session existed, so a clean exit alone is not evidence
		// that anything was closed. The Python original draws this distinction; the port did not.
		SessionTools.LogoutResult result =
				toolsReporting("No active session found", 0).endBrokerSession(true);

		assertThat(result.loggedOut()).isTrue();
		assertThat(result.message()).contains("nothing to end");
	}

	@Test
	@DisplayName("the confirmed logout names the command the user must run themselves")
	void confirmedLogoutPointsAtTheUsersOwnCommand() {
		// Logging back in is the user's supervised action, so the message has to hand it over
		// rather than imply the agent can restore what it just ended.
		SessionTools.LogoutResult result = toolsWith(new CountingTerminator()).endBrokerSession(true);

		assertThat(result.message()).contains("sc login --local-read-only");
	}
}
