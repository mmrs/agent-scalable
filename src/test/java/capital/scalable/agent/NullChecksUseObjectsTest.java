package capital.scalable.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Null is tested with {@code Objects.isNull} / {@code nonNull} (docs/conventions.md §4).
 *
 * <p>Pinned because the rule had drifted to 216 sites across 56 files while half the tree already
 * followed it — a convention nothing checks is a convention half the code ignores.
 *
 * <p>Comments and string literals are masked before the scan: prose about null is not a violation,
 * and neither is a literal that happens to contain the text.
 */
class NullChecksUseObjectsTest {

	private static final Path MAIN_SOURCES = Path.of("src", "main", "java");

	/**
	 * Block comment, line comment, text block, or string literal.
	 *
	 * <p>Every quantifier here is over a single character class, never over an alternation:
	 * Java compiles {@code (?:.|\n)*?} to recursion and overflows the stack on a long file,
	 * which surfaces as an errored guard rather than a failing one.
	 */
	private static final Pattern MASKABLE = Pattern.compile(
			"/\\*.*?\\*/|//[^\\n]*|\"\"\".*?\"\"\"|\"(?:\\\\.|[^\"\\\\])*\"",
			Pattern.DOTALL);

	private static final Pattern NULL_COMPARISON = Pattern.compile("(==|!=)\\s*null");

	private static String withoutCommentsAndLiterals(String source) {
		return MASKABLE.matcher(source).replaceAll(Matcher.quoteReplacement(""));
	}

	@Test
	@DisplayName("no production source compares to null with == or !=")
	void nullIsTestedThroughObjects() throws IOException {
		List<Path> sources;
		try (Stream<Path> tree = Files.walk(MAIN_SOURCES)) {
			sources = tree.filter(path -> path.toString().endsWith(".java")).toList();
		}

		// The guard must be able to fail: an empty scan would pass vacuously and read as clean.
		assertThat(sources).as("no production sources found — the scan is broken, not clean")
				.hasSizeGreaterThan(100);

		assertThat(sources).allSatisfy(source -> {
			String code = withoutCommentsAndLiterals(
					Files.readString(source, StandardCharsets.UTF_8));
			assertThat(NULL_COMPARISON.matcher(code).find())
					.as("%s compares to null directly — use Objects.isNull/nonNull, "
							+ "per docs/conventions.md §4", MAIN_SOURCES.relativize(source))
					.isFalse();
		});
	}
}
