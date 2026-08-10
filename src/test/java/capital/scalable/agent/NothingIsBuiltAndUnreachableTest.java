package capital.scalable.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Catches the failure this port made repeatedly: a component written, thoroughly unit-tested, and
 * never called.
 *
 * <p>Four were found by hand — the watchlist bands, the usage tally, the retry policy and the
 * extremes tracker. Each had passing tests and did nothing, because a unit verified in isolation
 * is still verified when isolation is the bug. Unit tests cannot see this; only the absence of a
 * caller can.
 *
 * <p>Deliberately a source scan rather than reflection. A bean can be constructed and still never
 * invoked, so "is it in the context" is the wrong question — "does anything mention it" is closer
 * to the real one.
 */
class NothingIsBuiltAndUnreachableTest {

	private static final Path MAIN = Path.of("src/main/java/capital/scalable/agent");

	/**
	 * Types that are legitimately referenced by nothing in main code, each with the reason.
	 * Adding an entry is a deliberate act; the reason is what makes it reviewable later.
	 */
	private static final Map<String, String> EXPECTED_WITHOUT_CALLERS = Map.of(
			"AgentServerApplication", "the entry point",
			"SecurityConfiguration", "a @Configuration, found by component scanning",
			"ScheduleConfiguration", "a @Configuration, found by component scanning",
			"PortfolioConfiguration", "a @Configuration, found by component scanning",
			"StoreConfiguration", "a @Configuration, found by component scanning",
			"ChatConfiguration", "a @Configuration, found by component scanning",
			"ConfigWriteGuard", "deliberate: it must exist before any config-writing tool does",
			"SupervisorDescriptor", "generates deployment files; invoked from the build, not at runtime",
			"ProdDatabaseGuard", "a @Profile(prod) @Component: constructed by scanning to veto startup, called by nothing");

	@Test
	@DisplayName("every component is reachable, or listed with a reason")
	void nothingIsOrphaned() throws IOException {
		List<String> orphans = new ArrayList<>();

		for (Path source : sources()) {
			String type = source.getFileName().toString().replace(".java", "");
			if (EXPECTED_WITHOUT_CALLERS.containsKey(type)) {
				continue;
			}
			if (declaresTools(source)) {
				// A tool holder is reached through its annotations by the MCP framework, so no
				// main class names it. Being a @Service is *not* enough on its own: WatchBand was
				// a @Service bean that nothing called, which is the bug this test exists for.
				continue;
			}
			if (!isMentionedElsewhere(type, source)) {
				orphans.add(type);
			}
		}

		assertThat(orphans)
				.as("built but never called — either wire it up, or list it with a reason:%n  %s",
						String.join("%n  ", orphans))
				.isEmpty();
	}

	@Test
	@DisplayName("the allowlist has no stale entries")
	void allowlistIsCurrent() throws IOException {
		// If something gets wired up, its excuse must be removed rather than left to understate
		// what is actually reachable — the same staleness guard the feature surface has.
		List<String> nowReachable = new ArrayList<>();

		for (Path source : sources()) {
			String type = source.getFileName().toString().replace(".java", "");
			if (EXPECTED_WITHOUT_CALLERS.containsKey(type)
					&& !type.endsWith("Configuration")
					&& !type.equals("AgentServerApplication")
					&& isMentionedElsewhere(type, source)) {
				nowReachable.add(type);
			}
		}

		assertThat(nowReachable)
				.as("these are wired up now; remove them from EXPECTED_WITHOUT_CALLERS:%n  %s",
						String.join("%n  ", nowReachable))
				.isEmpty();
	}

	@Test
	@DisplayName("the scan actually covers the application")
	void scanIsNotVacuous() throws IOException {
		// Every assertion above passes trivially on an empty scan.
		assertThat(sources()).hasSizeGreaterThan(40);
	}

	@Test
	@DisplayName("every excuse gives a reason")
	void everyExcuseIsExplained() {
		assertThat(EXPECTED_WITHOUT_CALLERS).allSatisfy((type, reason) ->
				assertThat(reason).as("%s must say why", type).isNotBlank());
	}

	/** Does this type expose MCP tools? Then the framework is its caller. */
	private static boolean declaresTools(Path source) throws IOException {
		return Files.readString(source).contains("@McpTool");
	}

	private static List<Path> sources() throws IOException {
		try (Stream<Path> files = Files.walk(MAIN)) {
			return files.filter(path -> path.toString().endsWith(".java")).toList();
		}
	}

	/** True when any other main source mentions the type by name. */
	private static boolean isMentionedElsewhere(String type, Path own) throws IOException {
		Set<String> word = Set.of(type);
		for (Path other : sources()) {
			if (other.equals(own)) {
				continue;
			}
			String text = Files.readString(other);
			for (String candidate : word) {
				if (text.matches("(?s).*\\b" + candidate + "\\b.*")) {
					return true;
				}
			}
		}
		return false;
	}
}
