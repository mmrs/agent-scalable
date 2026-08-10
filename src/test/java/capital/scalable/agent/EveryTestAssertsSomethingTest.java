package capital.scalable.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A test that checks nothing passes, and reads as coverage it does not provide.
 *
 * <p>This is not hypothetical here. Writing this suite produced at least four: an alert-hermeticity
 * test whose probe channel declared kinds that could never match the alert it sent, a concurrency
 * test with a counter nothing incremented, a JSON-shape test guarded by a condition that was never
 * true, and a permission test masked by a second guard reached first. Each was found by accident.
 * Once is bad luck; four times is a category, and a category deserves a check rather than vigilance.
 *
 * <p>The recognised forms are deliberately broad — AssertJ, JUnit, Mockito verification, MockMvc
 * expectations and ArchUnit rule checks all count — because the failure being caught is a test that
 * asserts *nothing at all*, not one that asserts in an unfamiliar dialect.
 */
class EveryTestAssertsSomethingTest {

	private static final Path TESTS = Path.of("src/test/java");

	/** Anything that can fail a test. A method containing none of these cannot. */
	private static final List<String> ASSERTION_FORMS = List.of(
			"assertThat", "assertThrows", "assertAll", "assertEquals", "assertTrue", "assertFalse",
			"assertNotNull", "assertNull", "assertDoesNotThrow", "fail(",
			"verify(", "verifyNoInteractions", "verifyNoMoreInteractions",
			".andExpect(", ".check(", "shouldHaveNoViolations");

	/**
	 * Methods allowed to assert nothing, each for a stated reason.
	 *
	 * <p>Kept as a named list rather than a pattern so that adding one is a deliberate act with a
	 * justification attached, which is exactly what the four accidents lacked.
	 */
	private static final Set<String> PERMITTED = Set.of(
			// Writes a rendered sample to a path given by -Dsample.out for a human to look at, and
			// returns immediately when that property is absent. A tool, not a claim.
			"writesASampleForInspection");

	private record TestMethod(String file, String name) {
	}

	private static List<TestMethod> withoutAssertions() throws IOException {
		Pattern method = Pattern.compile("@Test\\b(.*?)\\n\\t\\}", Pattern.DOTALL);
		Pattern named = Pattern.compile("void (\\w+)\\(");
		List<TestMethod> bare = new ArrayList<>();
		try (Stream<Path> files = Files.walk(TESTS)) {
			for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
				String text = Files.readString(file);
				Matcher matcher = method.matcher(text);
				while (matcher.find()) {
					String body = matcher.group(1);
					Matcher name = named.matcher(body);
					if (!name.find() || PERMITTED.contains(name.group(1))) {
						continue;
					}
					if (ASSERTION_FORMS.stream().noneMatch(body::contains)) {
						bare.add(new TestMethod(file.getFileName().toString(), name.group(1)));
					}
				}
			}
		}
		return bare;
	}

	@Test
	@DisplayName("no test method passes without checking anything")
	void everyTestAsserts() throws IOException {
		List<String> bare = withoutAssertions().stream()
				.map(m -> m.file() + ":" + m.name())
				.toList();

		assertThat(bare)
				.as("these can only pass:%n  %s", String.join("%n  ", bare))
				.isEmpty();
	}

	@Test
	@DisplayName("the scan reaches the suite it claims to guard")
	void scanIsNotVacuous() throws IOException {
		// This class would be the joke it is meant to prevent if the walk found nothing.
		try (Stream<Path> files = Files.walk(TESTS)) {
			long count = files.filter(p -> p.toString().endsWith("Test.java")).count();
			assertThat(count).as("test classes discovered").isGreaterThan(50);
		}
	}

	@Test
	@DisplayName("no test class is invisible to the runner")
	void everyTestClassIsExecuted() throws IOException {
		// The sibling failure to a test that checks nothing: a test class that never runs. Surefire
		// collects by name, so a class holding @Test methods under a name it does not match
		// contributes zero while looking like coverage in the source tree. An abstract base is
		// exempt — RepositoryContract is the intended shape, seven tests inherited by both the
		// in-memory and the Mongo implementation.
		List<String> unreachable = new ArrayList<>();
		try (Stream<Path> files = Files.walk(TESTS)) {
			for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
				String text = Files.readString(file);
				if (!text.contains("@Test")) {
					continue;
				}
				String name = file.getFileName().toString().replace(".java", "");
				boolean collected = name.endsWith("Test") || name.endsWith("Tests")
						|| name.startsWith("Test");
				boolean abstractBase = text.contains("abstract class " + name);
				if (!collected && !abstractBase) {
					unreachable.add(name);
				}
			}
		}

		assertThat(unreachable)
				.as("hold @Test methods but are never run:%n  %s", String.join("%n  ", unreachable))
				.isEmpty();
	}
}
