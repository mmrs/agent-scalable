package capital.scalable.agent.safety;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Rule 2's other half. Logging out is the user's own terminal action: no tool on the server ends
 * the session, and the ordinary broker client refuses the verb, so there is no route at all.
 *
 * <p>No session-ending tool is declared at all; {@code DeclaredToolsAreSafeTest} and
 * {@code ChatCannotEndTheSessionTest} pin that absence.
 *
 * <p>What this pins is the other side: the CLI route offers none either.
 */
class LogoutIsExplicitOnlyTest {

	@Test
	@DisplayName("the ordinary broker client refuses logout, so the CLI route stays closed")
	void clientRefusesLogout() {
		// If this ever passes, logout has a route again and rule 2 has a hole.
		CommandGuard guard = new CommandGuard(
				List.of("login", "logout", "installation-code"), List.of("whoami", "logout"));
		ScClient client = ScClient.offline(guard,
				Path.of("tests", "fixtures").toAbsolutePath().normalize());
		assertThatExceptionOfType(CommandGuard.SupervisedCommandException.class)
				.isThrownBy(() -> client.run("logout"));
	}
}
