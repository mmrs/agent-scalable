package capital.scalable.agent.safety;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.client.CommandGuard.ForbiddenCommandException;
import capital.scalable.agent.broker.client.CommandGuard.SupervisedCommandException;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.portfolio.config.PortfolioConfiguration;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Pins the guard the application actually runs, not a copy.
 *
 * <p>Every other guard test constructs its own {@link CommandGuard} with hand-copied lists, so an
 * edit to the production lists in {@code PortfolioConfiguration} — say, a write command added to
 * the allow list — would leave all of them green.
 *
 * <p>The reflective tool-surface tests catch a new MCP tool; nothing else catches a widened broker
 * command surface. This class autowires the real bean and asserts against it, so the lists
 * themselves are what a change has to get past.
 */
class ProductionCommandSurfaceTest extends BaseIT {

	@Autowired
	private CommandGuard guard;

	@Test
	@DisplayName("the production surface is exactly the enumerated reads")
	void surfaceIsExactlyTheEnumeratedReads() {
		// Exact, not allSatisfy: a new entry must fail this test and be added here deliberately,
		// in the same review that adds it to the configuration.
		assertThat(this.guard.permitted()).containsExactlyInAnyOrder(
				"capabilities", "whoami", "broker overview", "broker holdings",
				"broker watchlist", "broker quote", "broker transactions",
				"broker transaction details",
				"broker cash-breakdown", "broker chart");
	}

	@Test
	@DisplayName("the production guard refuses trades, including variants it never enumerated")
	void productionGuardRefusesTrades() {
		assertThatExceptionOfType(ForbiddenCommandException.class)
				.isThrownBy(() -> this.guard.check("broker trade"));
		assertThatExceptionOfType(ForbiddenCommandException.class)
				.isThrownBy(() -> this.guard.check("broker trade limit"));
	}

	@Test
	@DisplayName("the production guard keeps authentication supervised")
	void productionGuardKeepsAuthenticationSupervised() {
		assertThatExceptionOfType(SupervisedCommandException.class)
				.isThrownBy(() -> this.guard.check("login"));
		assertThatExceptionOfType(SupervisedCommandException.class)
				.isThrownBy(() -> this.guard.check("logout"));
		assertThatExceptionOfType(SupervisedCommandException.class)
				.isThrownBy(() -> this.guard.check("installation-code"));
	}
}
