package capital.scalable.agent.broker.service;

import java.time.Clock;
import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.usage.service.UsageRecorderService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The one path that can actually end a session, exercised without ending one.
 *
 * <p>Every test that touches logout replaces this class, correctly — calling the real method would
 * end a real session. The consequence is that its process handling had never run: what it does
 * with a missing binary, and whether it reports what the CLI actually said.
 *
 * <p>A wrong answer here is not abstract. Reporting success when the logout failed leaves the user
 * believing a session is closed while it is open, which is the opposite of the guarantee logging
 * out is supposed to provide.
 *
 * <p>The executable is a constructor parameter, so pointing it at a harmless binary exercises the
 * subprocess handling with nothing at stake. {@code sc} is never involved.
 */
class SessionTerminatorProcessTest {

	@Test
	@DisplayName("what the CLI printed is what gets reported")
	void reportsTheCliOutput() {
		// /bin/echo receives "logout" as its argument and prints it back, which is enough to show
		// the output is captured and returned rather than discarded.
		SessionTerminatorService terminator = new SessionTerminatorService("/bin/echo", Duration.ofSeconds(5), UsageRecorderService.inMemory(Clock.systemUTC()));

		assertThat(terminator.logout().output()).isEqualTo("logout");
	}

	@Test
	@DisplayName("output is stripped, so a trailing newline is not reported as content")
	void outputIsStripped() {
		// echo appends a newline; a message rendered straight into a terminal would carry it.
		assertThat(new SessionTerminatorService("/bin/echo", Duration.ofSeconds(5), UsageRecorderService.inMemory(Clock.systemUTC())).logout().output())
				.doesNotContain("\n");
	}

	@Test
	@DisplayName("a missing binary says so, naming the binary")
	void missingBinaryIsExplained() {
		// The user has to act on this, so it must name what was not found rather than surfacing
		// an IOException about a path they never typed.
		SessionTerminatorService terminator =
				new SessionTerminatorService("/nonexistent/sc-binary", Duration.ofSeconds(5), UsageRecorderService.inMemory(Clock.systemUTC()));

		assertThatThrownBy(terminator::logout)
				.isInstanceOf(BrokerException.class)
				.hasMessageContaining("/nonexistent/sc-binary")
				.hasMessageContaining("not on PATH");
	}

	@Test
	@DisplayName("a non-zero exit is still reported rather than swallowed")
	void nonZeroExitStillReports() {
		// /usr/bin/false ignores its argument and exits 1 with no output. The method reports what
		// the CLI said, which is nothing — it must not invent a success message.
		SessionTerminatorService.Outcome outcome =
				new SessionTerminatorService("/usr/bin/false", Duration.ofSeconds(5), UsageRecorderService.inMemory(Clock.systemUTC())).logout();

		// The exit code is what distinguishes a failed logout from a successful silent one, and
		// discarding it is what let the tool claim a session had ended when it had not.
		assertThat(outcome.output()).isEmpty();
		assertThat(outcome.succeeded()).isFalse();
		assertThat(outcome.exitCode()).isEqualTo(1);
	}
}
