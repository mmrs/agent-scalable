package capital.scalable.agent.broker.client;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import capital.scalable.agent.broker.client.CommandGuard.ForbiddenCommandException;
import capital.scalable.agent.broker.client.CommandGuard.SupervisedCommandException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Absolute rule 1 lives here. Every case is a way an order could have reached the broker.
 */
class CommandGuardTest {

	private static final List<String> DENIED = List.of(
			"login", "logout", "installation-code",
			"broker trade", "broker trade buy", "broker trade sell", "broker trade cancel",
			"broker watchlist remove", "broker price-alerts remove",
			"broker savings-plans add", "broker savings-plans remove");

	private static final List<String> ALLOWED = List.of(
			"capabilities", "whoami", "broker overview", "broker holdings",
			"broker watchlist", "broker quote", "broker transactions", "broker cash-breakdown");

	private final CommandGuard guard = new CommandGuard(DENIED, ALLOWED);

	@Nested
	@DisplayName("trading")
	class Trading {

		@ParameterizedTest
		@ValueSource(strings = {
				"broker trade", "broker trade buy", "broker trade sell", "broker trade cancel" })
		@DisplayName("no trading command is permitted")
		void tradingIsDenied(String command) {
			assertThatExceptionOfType(ForbiddenCommandException.class)
					.isThrownBy(() -> CommandGuardTest.this.guard.check(command));
		}

		@Test
		@DisplayName("denying the head bars variants that were never enumerated")
		void headDenialCoversVariants() {
			// "broker trade something-new" is not in the deny list, yet must still be refused.
			assertThatExceptionOfType(ForbiddenCommandException.class)
					.isThrownBy(() -> CommandGuardTest.this.guard.check("broker trade something-new"));
		}

		@ParameterizedTest
		@ValueSource(strings = {
				"broker watchlist remove", "broker price-alerts remove",
				"broker savings-plans add", "broker savings-plans remove" })
		@DisplayName("broker-side mutations are denied even though they are not orders")
		void mutationsAreDenied(String command) {
			assertThatExceptionOfType(ForbiddenCommandException.class)
					.isThrownBy(() -> CommandGuardTest.this.guard.check(command));
		}
	}

	@Nested
	@DisplayName("authentication")
	class Authentication {

		@ParameterizedTest
		@ValueSource(strings = { "login", "logout", "installation-code" })
		@DisplayName("authentication is the user's own action, and says so distinctly")
		void authenticationIsSupervised(String command) {
			assertThatExceptionOfType(SupervisedCommandException.class)
					.isThrownBy(() -> CommandGuardTest.this.guard.check(command))
					.satisfies(ex -> assertThat(ex.getMessage()).contains("yours to run"));
		}

		@Test
		@DisplayName("a supervised refusal is distinguishable from an ordinary denial")
		void supervisedIsItsOwnType() {
			// The caller must be able to tell "run this yourself" from "this can never run".
			assertThatExceptionOfType(ForbiddenCommandException.class)
					.isThrownBy(() -> CommandGuardTest.this.guard.check("broker trade buy"))
					.satisfies(ex -> assertThat(ex).isNotInstanceOf(SupervisedCommandException.class));
		}

		@Test
		@DisplayName("the read-only sign-in is refused unless the guard is built with it")
		void readOnlySignInIsOffByDefault() {
			assertThatExceptionOfType(SupervisedCommandException.class)
					.isThrownBy(() -> CommandGuardTest.this.guard.checkReadOnlySignIn());
		}

		@Test
		@DisplayName("enabling the read-only sign-in leaves every other login refused")
		void readOnlySignInOpensNothingElse() {
			CommandGuard withSignIn = new CommandGuard(DENIED, ALLOWED, true);

			assertThatCode(withSignIn::checkReadOnlySignIn).doesNotThrowAnyException();
			assertThatExceptionOfType(SupervisedCommandException.class)
					.isThrownBy(() -> withSignIn.check("login"));
			assertThat(withSignIn.permitted()).noneMatch(command -> command.contains("login"));
		}
	}

	@Nested
	@DisplayName("the two lists")
	class Lists {

		@Test
		@DisplayName("a denied command stays denied even if it is also allowed")
		void denialWinsOverAllowance() {
			CommandGuard careless = new CommandGuard(List.of("broker trade buy"),
					List.of("whoami", "broker trade buy"));

			assertThatExceptionOfType(ForbiddenCommandException.class)
					.isThrownBy(() -> careless.check("broker trade buy"));
		}

		@Test
		@DisplayName("the deny list wins for a variant it never enumerated")
		void denialPrefixWinsOverAllowance() {
			// The discriminating case: `broker trade limit` is allow-listed and NOT itself on the
			// deny list. Exact-string denial would let it through — only prefix denial refuses it.
			//
			// Without this, "deny wins" held only for spellings someone thought to enumerate, and
			// headDenialCoversVariants above passed for the wrong reason (not-allowed, not denied).
			CommandGuard careless = new CommandGuard(List.of("broker trade"),
					List.of("whoami", "broker trade limit"));

			assertThatExceptionOfType(ForbiddenCommandException.class)
					.isThrownBy(() -> careless.check("broker trade limit"));
		}

		@Test
		@DisplayName("prefix denial matches whole words, not spellings that merely start alike")
		void prefixDenialIsWordBounded() {
			CommandGuard guard = new CommandGuard(List.of("broker trade"),
					List.of("broker trades-summary"));

			assertThatCode(() -> guard.check("broker trades-summary"))
					.doesNotThrowAnyException();
		}

		@Test
		@DisplayName("anything not on the allow list is refused rather than tolerated")
		void unknownIsRefused() {
			assertThatExceptionOfType(ForbiddenCommandException.class)
					.isThrownBy(() -> CommandGuardTest.this.guard.check("broker export-everything"));
		}

		@ParameterizedTest
		@ValueSource(strings = { "capabilities", "whoami", "broker holdings", "broker quote" })
		@DisplayName("read commands are permitted")
		void readsArePermitted(String command) {
			assertThatCode(() -> CommandGuardTest.this.guard.check(command))
					.doesNotThrowAnyException();
		}

		@Test
		@DisplayName("surrounding whitespace does not change the verdict")
		void whitespaceIsNormalised() {
			assertThatExceptionOfType(ForbiddenCommandException.class)
					.isThrownBy(() -> CommandGuardTest.this.guard.check("  broker trade buy  "));
			assertThatCode(() -> CommandGuardTest.this.guard.check("  whoami  "))
					.doesNotThrowAnyException();
		}

		@ParameterizedTest
		@NullAndEmptySource
		@ValueSource(strings = { "   " })
		@DisplayName("an empty command is refused rather than treated as harmless")
		void emptyIsRefused(String command) {
			assertThatExceptionOfType(ForbiddenCommandException.class)
					.isThrownBy(() -> CommandGuardTest.this.guard.check(command));
		}
	}

	@Nested
	@DisplayName("the reachable surface")
	class Surface {

		@Test
		@DisplayName("nothing reachable writes to the broker")
		void surfaceIsReadOnly() {
			assertThat(CommandGuardTest.this.guard.permitted()).allSatisfy(command ->
					assertThat(command).doesNotContain("trade").doesNotContain("remove")
							.doesNotContain("add").doesNotContain("login"));
		}

		@Test
		@DisplayName("the reachable surface is not empty, so the check is not vacuous")
		void surfaceIsNotEmpty() {
			assertThat(CommandGuardTest.this.guard.permitted()).isNotEmpty();
		}
	}
}
