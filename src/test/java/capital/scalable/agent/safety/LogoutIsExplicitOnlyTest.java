package capital.scalable.agent.safety;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.SessionTerminatorService;
import capital.scalable.agent.mcp.SessionTools;
import capital.scalable.agent.usage.service.UsageRecorderService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Rule 2's other half. Logging out only ever reduces access, so it is allowed — but "allowed"
 * means on request, not whenever it seems tidy.
 */
class LogoutIsExplicitOnlyTest {

	/** Counts invocations without ever running the real command. */
	private static final class CountingTerminator extends SessionTerminatorService {

		private final AtomicInteger calls = new AtomicInteger();

		private CountingTerminator() {
			super("sc", Duration.ofSeconds(1),
					UsageRecorderService.inMemory(Clock.systemUTC()));
		}

		@Override
		public Outcome logout() {
			this.calls.incrementAndGet();
			return new Outcome("session ended", 0);
		}
	}

	private static SessionTools tools(SessionTerminatorService terminator) {
		CommandGuard guard = new CommandGuard(
				List.of("login", "logout", "installation-code"), List.of("whoami"));
		ScClient client = ScClient.offline(guard,
				Path.of("tests", "fixtures").toAbsolutePath().normalize());
		return new SessionTools(client, new SessionModeDetectorService(), terminator);
	}

	@Test
	@DisplayName("an unconfirmed request does not end the session")
	void unconfirmedDoesNothing() {
		// This is the "seemed tidy" case, and it is the one that matters.
		CountingTerminator terminator = new CountingTerminator();

		SessionTools.LogoutResult result = tools(terminator).endBrokerSession(false);

		assertThat(result.loggedOut()).isFalse();
		assertThat(terminator.calls).hasValue(0);
	}

	@Test
	@DisplayName("an unconfirmed refusal explains the cost of the action")
	void refusalExplains() {
		assertThat(tools(new CountingTerminator()).endBrokerSession(false).message())
				.contains("re-establish");
	}

	@Test
	@DisplayName("a confirmed request ends the session exactly once")
	void confirmedEndsSession() {
		CountingTerminator terminator = new CountingTerminator();

		SessionTools.LogoutResult result = tools(terminator).endBrokerSession(true);

		assertThat(result.loggedOut()).isTrue();
		assertThat(terminator.calls).hasValue(1);
		// And it tells the user how to get back, since the agent will not do it for them.
		assertThat(result.message()).contains("--local-read-only");
	}

	@Test
	@DisplayName("the ordinary broker client still refuses logout, so there is one path only")
	void clientStillRefusesLogout() {
		// If this ever passes, logout has a second route and the narrow path stops being narrow.
		CommandGuard guard = new CommandGuard(
				List.of("login", "logout", "installation-code"), List.of("whoami", "logout"));
		ScClient client = ScClient.offline(guard,
				Path.of("tests", "fixtures").toAbsolutePath().normalize());

		assertThatExceptionOfType(CommandGuard.SupervisedCommandException.class)
				.isThrownBy(() -> client.run("logout"));
	}

	@Test
	@DisplayName("reading the session never ends it")
	void readingIsSafe() {
		CountingTerminator terminator = new CountingTerminator();
		tools(terminator).getSessionStatus();

		assertThat(terminator.calls).hasValue(0);
	}
}
