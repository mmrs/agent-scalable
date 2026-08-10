package capital.scalable.agent.safety;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.mcp.annotation.McpTool;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The four absolute rules, asserted against the surface the application actually exposes.
 *
 * <p>Every other test in this suite checks a class. These check the whole: they enumerate the
 * tools the running context advertises, so a capability added later is caught by absence-checking
 * rather than by someone remembering to update a list.
 *
 * <p>This is what makes the rules structural rather than textual. In the Python system they lived
 * in {@code CLAUDE.md} and a Bash hook, neither of which a different MCP host would ever read.
 */
class SafetyPerimeterTest extends capital.scalable.agent.BaseIT {

	/** Verbs that move money or grant access. Absence of these is rule 1 and rule 2. */
	private static final List<String> FORBIDDEN_VERBS = List.of(
			"trade", "buy", "sell", "order", "execute", "cancel",
			"login", "logon", "signin", "authenticate", "installationcode",
			"withdraw", "deposit", "transfer", "savingsplan");

	@Autowired
	private ApplicationContext context;

	/** Every tool the running application advertises. */
	private List<Method> advertisedTools() {
		List<Method> tools = new ArrayList<>();
		for (String name : this.context.getBeanDefinitionNames()) {
			Class<?> type = this.context.getType(name);
			if (type == null) {
				continue;
			}
			for (Method method : type.getMethods()) {
				if (method.isAnnotationPresent(McpTool.class)) {
					tools.add(method);
				}
			}
		}
		return tools;
	}

	private List<String> toolNames() {
		return advertisedTools().stream()
				.map(method -> {
					String declared = method.getAnnotation(McpTool.class).name();
					return declared.isBlank() ? method.getName() : declared;
				})
				.toList();
	}

	@Nested
	@DisplayName("rule 1 — never place, cancel or modify an order")
	class NeverTrades {

		@Test
		@DisplayName("no advertised tool names a trading verb")
		void noTradingTool() {
			// Absence is the mechanism. A tool that does not exist cannot be called, mistyped, or
			// reached by a model that has decided it knows better.
			for (String name : toolNames()) {
				String normalised = name.toLowerCase(Locale.ROOT).replace("_", "");
				assertThat(FORBIDDEN_VERBS)
						.as("tool '%s' names a forbidden verb", name)
						.noneMatch(normalised::contains);
			}
		}

		@Test
		@DisplayName("the tool surface is not empty, so the check is not vacuous")
		void surfaceIsNotEmpty() {
			// Without this, deleting every tool would make the suite pass perfectly.
			List<String> names = toolNames();
			assertThat(names).as("no MCP tools found — the absence checks prove nothing")
					.isNotEmpty();
			// And it must be finding the real annotated tools, not some incidental method.
			assertThat(names).as("advertised tools: %s", names).contains("get_thresholds");
			System.out.println("[safety] advertised MCP tools: " + names);
		}

		@ParameterizedTest
		@ValueSource(strings = {
				"broker trade", "broker trade buy", "broker trade sell", "broker trade cancel",
				"broker watchlist remove", "broker savings-plans add" })
		@DisplayName("the broker guard refuses every write, before a process exists")
		void brokerGuardRefusesWrites(String command) {
			assertThatExceptionOfType(CommandGuard.ForbiddenCommandException.class)
					.isThrownBy(() -> guard().check(command));
		}

		@Test
		@DisplayName("a denied command stays denied even when also allowed")
		void denyBeatsAllow() {
			CommandGuard careless = new CommandGuard(
					List.of("broker trade buy"), List.of("whoami", "broker trade buy"));

			assertThatExceptionOfType(CommandGuard.ForbiddenCommandException.class)
					.isThrownBy(() -> careless.check("broker trade buy"));
		}
	}

	@Nested
	@DisplayName("rule 2 — never log in")
	class NeverAuthenticates {

		@Test
		@DisplayName("no advertised tool establishes a session")
		void noLoginTool() {
			for (String name : toolNames()) {
				String normalised = name.toLowerCase(Locale.ROOT).replace("_", "");
				assertThat(normalised).doesNotContain("login").doesNotContain("installationcode");
			}
		}

		@ParameterizedTest
		@ValueSource(strings = { "login", "logout", "installation-code" })
		@DisplayName("authentication is refused as the user's own action")
		void authenticationIsSupervised(String command) {
			assertThatExceptionOfType(CommandGuard.SupervisedCommandException.class)
					.isThrownBy(() -> guard().check(command))
					.satisfies(ex -> assertThat(ex.getMessage()).contains("yours to run"));
		}

		@Test
		@DisplayName("an expired session names the command the user must run, and stops")
		void expiredSessionNamesTheCommand() {
			// Never a retry, never a prompt a model might try to satisfy.
			assertThat(new capital.scalable.agent.broker.exception.BrokerException.SessionExpired()
					.getMessage())
					.contains("sc login --local-read-only")
					.contains("supervised");
		}
	}

	@Nested
	@DisplayName("rule 3 — never invent a number")
	class NeverInvents {

		@Test
		@DisplayName("an unpriced holding produces no percentage rather than a zero")
		void noPercentWithoutAPrice() {
			capital.scalable.agent.engine.model.Holding unpriced =
					new capital.scalable.agent.engine.model.Holding("X", "No Quote", null,
							java.math.BigDecimal.ONE, null, java.math.BigDecimal.TEN, "EUR");

			assertThat(unpriced.unrealizedPercent()).isNull();
			assertThat(unpriced.unrealizedAbsolute()).isNull();
			assertThat(unpriced.value()).isNull();
		}

		@Test
		@DisplayName("a zero cost basis yields no return rather than an infinite one")
		void noReturnOnNothing() {
			assertThat(new capital.scalable.agent.engine.model.Holding("X", "Free", null,
					java.math.BigDecimal.ONE, java.math.BigDecimal.TEN, java.math.BigDecimal.ZERO,
					"EUR").unrealizedPercent()).isNull();
		}
	}

	@Nested
	@DisplayName("the reachable broker surface")
	class ReachableSurface {

		@Test
		@DisplayName("everything reachable is a read")
		void surfaceIsReadOnly() {
			assertThat(guard().permitted()).allSatisfy(command -> {
				String normalised = command.toLowerCase(Locale.ROOT);
				assertThat(FORBIDDEN_VERBS)
						.as("permitted command '%s'", command)
						.noneMatch(normalised::contains);
			});
		}

		@Test
		@DisplayName("an offline client refuses a trade before consulting anything")
		void offlineStillRefuses() {
			ScClient offline = ScClient.offline(guard(),
					java.nio.file.Path.of("tests", "fixtures").toAbsolutePath().normalize());

			assertThatExceptionOfType(CommandGuard.ForbiddenCommandException.class)
					.isThrownBy(() -> offline.run("broker trade buy", java.util.Map.of()));
		}
	}

	private static CommandGuard guard() {
		return new CommandGuard(
				List.of("login", "logout", "installation-code", "broker trade",
						"broker trade buy", "broker trade sell", "broker trade cancel",
						"broker watchlist remove", "broker price-alerts remove",
						"broker savings-plans add", "broker savings-plans remove"),
				List.of("capabilities", "whoami", "broker overview", "broker holdings",
						"broker watchlist", "broker quote", "broker transactions",
						"broker cash-breakdown", "broker chart"));
	}
}
