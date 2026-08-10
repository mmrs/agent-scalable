package capital.scalable.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A comment that names the test constraining it must name one that exists.
 *
 * <p>{@code SessionTools} documented that {@code SessionToolsTest} pinned its logout confirmation.
 * No such file existed. The refusal was implemented correctly, so nothing was broken — but the only
 * tool on this server with a side effect was the only one whose behaviour nothing checked, and the
 * comment was what made that invisible. A reader had no reason to look.
 *
 * <p>The failure is not the missing test. It is a claim about the system that no mechanism
 * enforced, which is the same shape as every other defect this port has produced: a component built
 * and not wired, a check that could not fail, a guard that never saw the case it was written for.
 * Prose asserting a guarantee is the weakest form any of them takes, because it reads exactly like
 * the strongest.
 */
class ClaimedTestsExistTest {

	private static final Path MAIN = Path.of("src/main/java");

	private static final Path TESTS = Path.of("src/test/java");

	/** {@code SomethingTest} in a comment, however it is marked up. */
	private static final Pattern CLAIMED = Pattern.compile("\\b([A-Z][A-Za-z0-9]*Test)\\b");

	@Test
	@DisplayName("every test named in main code exists")
	void claimedTestsExist() throws IOException {
		List<String> dangling = new ArrayList<>();

		for (Path source : sourcesUnder(MAIN)) {
			Matcher matcher = CLAIMED.matcher(Files.readString(source));
			while (matcher.find()) {
				String claimed = matcher.group(1);
				if (!testExists(claimed)) {
					dangling.add("%s claims %s".formatted(source.getFileName(), claimed));
				}
			}
		}

		assertThat(dangling)
				.as("these name a test that does not exist — write it, or stop claiming it:%n  %s",
						String.join("%n  ", dangling))
				.isEmpty();
	}

	@Test
	@DisplayName("the scan reaches main code at all")
	void scanIsNotVacuous() throws IOException {
		// Every assertion above passes trivially on an empty file list.
		assertThat(sourcesUnder(MAIN)).hasSizeGreaterThan(40);
	}

	@Test
	@DisplayName("the pattern actually matches a claim")
	void patternFindsAClaim() {
		// Guards the guard: a regex that matches nothing would report a clean sweep forever.
		assertThat(CLAIMED.matcher("pinned by {@code SessionToolsTest} elsewhere").find()).isTrue();
	}

	private static boolean testExists(String simpleName) throws IOException {
		try (Stream<Path> files = Files.walk(TESTS)) {
			return files.anyMatch(path -> path.getFileName().toString().equals(simpleName + ".java"));
		}
	}

	private static List<Path> sourcesUnder(Path root) throws IOException {
		try (Stream<Path> files = Files.walk(root)) {
			return files.filter(path -> path.toString().endsWith(".java")).toList();
		}
	}
}
