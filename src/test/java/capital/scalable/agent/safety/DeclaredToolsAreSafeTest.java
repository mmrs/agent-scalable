package capital.scalable.agent.safety;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every tool this codebase declares is safe, whether or not it is wired.
 *
 * <p>{@code SafetyPerimeterTest} enumerates tools from the running application context, so it only
 * ever sees what that test's configuration happens to register.
 *
 * <p>Two surfaces already differ for exactly this reason — {@code monitor_run_cycle} appears in
 * the feature-surface test and not in the safety one, because the monitor is disabled there.
 *
 * <p>A tool declared behind any condition the test does not satisfy is therefore never checked at
 * all.
 *
 * <p>Demonstrated rather than assumed: a class declaring {@code @McpTool} and registered as no
 * bean was added, and the perimeter test passed without ever seeing it.
 *
 * <p>This scan reads the source, so the question it answers is "what does this codebase declare"
 * rather than "what did this test manage to start".
 *
 * <p>The context scan is still the more faithful one — it catches a tool registered by a mechanism
 * no regex would find. These are complements: one asks what runs, the other asks what exists.
 */
class DeclaredToolsAreSafeTest {

	private static final Path MAIN = Path.of("src/main/java");

	/** Verbs that move money or grant access, kept identical to {@link SafetyPerimeterTest}. */
	private static final List<String> FORBIDDEN_VERBS = List.of(
			"trade", "buy", "sell", "order", "execute", "cancel",
			"login", "logon", "signin", "authenticate", "installationcode",
			"withdraw", "deposit", "transfer", "savingsplan");

	private static final Pattern TOOL_NAME =
			Pattern.compile("@McpTool\\s*\\(\\s*name\\s*=\\s*\"([^\"]+)\"", Pattern.DOTALL);

	@Test
	@DisplayName("no declared tool names a forbidden verb")
	void noDeclaredToolIsForbidden() throws IOException {
		List<String> offending = new ArrayList<>();

		for (String name : declaredToolNames()) {
			// The read-only sign-in rule 2 names, exempt by exact name only.
			if (name.equals(SafetyPerimeterTest.READ_ONLY_SIGN_IN_TOOL)) {
				continue;
			}
			String flattened = name.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
			for (String verb : FORBIDDEN_VERBS) {
				if (flattened.contains(verb)) {
					offending.add(name + " (matches '" + verb + "')");
				}
			}
		}

		assertThat(offending)
				.as("a declared tool names a forbidden verb — this agent never trades or logs in:%n  %s",
						String.join("%n  ", offending))
				.isEmpty();
	}

	@Test
	@DisplayName("the scan finds the tools that exist")
	void scanIsNotVacuous() throws IOException {
		// Every assertion above passes on an empty list, which is precisely how the context-based
		// check missed an unwired tool. A regex that stops matching must fail loudly.
		assertThat(declaredToolNames())
				.as("no @McpTool found in main source — the pattern has stopped matching")
				.hasSizeGreaterThanOrEqualTo(12);
	}

	@Test
	@DisplayName("the pattern matches a realistic declaration")
	void patternMatchesRealDeclarations() {
		// Guards the guard, including the multi-line form every real tool here uses.
		String declaration = """
				@McpTool(name = "portfolio_status",
						description = "Current holdings ...")
				""";

		Matcher matcher = TOOL_NAME.matcher(declaration);
		assertThat(matcher.find()).isTrue();
		assertThat(matcher.group(1)).isEqualTo("portfolio_status");
	}

	@Test
	@DisplayName("no declared tool ends the session; the only session tool reads it")
	void noToolEndsTheSession() throws IOException {
		// Ending the session is the user's own terminal command, and a capability nobody may have
		// is advertised to nobody. Listing the one session tool is the assertion — a second has to
		// be added here deliberately.
		assertThat(declaredToolNames())
				.filteredOn(name -> name.contains("session"))
				.containsExactly("broker_session_status");
	}

	private static List<String> declaredToolNames() throws IOException {
		List<String> names = new ArrayList<>();
		try (Stream<Path> files = Files.walk(MAIN)) {
			for (Path source : files.filter(p -> p.toString().endsWith(".java")).toList()) {
				Matcher matcher = TOOL_NAME.matcher(Files.readString(source));
				while (matcher.find()) {
					names.add(matcher.group(1));
				}
			}
		}
		return names;
	}
}
