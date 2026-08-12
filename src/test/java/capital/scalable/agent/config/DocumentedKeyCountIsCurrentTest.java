package capital.scalable.agent.config;

import java.util.Locale;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The documented number of configuration keys is the actual number.
 *
 * <p>Written because the prose went stale the same day two keys were added, by the person adding
 * them. A count in a sentence has no way to notice that the thing it counts has changed, and
 * "22 bound keys" is exactly the sort of claim a reader trusts precisely because it is specific.
 *
 * <p>Counted from the validation annotations rather than by parsing the record: every leaf property
 * carries a bare {@code @NotNull}, while the section holders carry {@code @Valid @NotNull}, so the
 * two are distinguishable without knowing anything about the shape of the types.
 */
class DocumentedKeyCountIsCurrentTest {

	private static final Path DOC = Path.of("docs", "java-server.md");

	private static final Path[] SOURCES = {
		Path.of("src/main/java/capital/scalable/agent/config/AgentProperties.java"),
		Path.of("src/main/java/capital/scalable/agent/config/VerdictProperties.java"),
		Path.of("src/main/java/capital/scalable/agent/config/AlertsProperties.java"),
	};

	/**
	 * Counted separately from the rest, because the two numbers mean different things.
	 *
	 * <p>The agent count is what the generator has to reproduce from {@code agent.toml}, so it is
	 * the one the chain of comparisons is about. Chat keys have no TOML twin the server binds —
	 * they were CLI-side settings before — so folding them into that number would make a claim
	 * about generator coverage that the generator has nothing to do with.
	 */
	private static final Path CHAT_SOURCE =
			Path.of("src/main/java/capital/scalable/agent/config/ChatProperties.java");

	private static int boundLeafKeys(Path... sources) throws IOException {
		int leaves = 0;
		for (Path source : sources) {
			String text = Files.readString(source);
			Matcher matcher = Pattern.compile("(@Valid\\s+)?@NotNull").matcher(text);
			while (matcher.find()) {
				if (matcher.group(1) == null) {
					leaves++;
				}
			}
		}
		return leaves;
	}

	private static int boundLeafKeys() throws IOException {
		return boundLeafKeys(SOURCES);
	}

	@Test
	@DisplayName("docs/java-server.md states the number of keys that actually exist")
	void documentedCountMatches() throws IOException {
		int actual = boundLeafKeys();
		Matcher documented = Pattern.compile("(\\d+) bound keys").matcher(Files.readString(DOC));

		assertThat(documented.find()).as("the doc must state a key count at all").isTrue();
		assertThat(Integer.parseInt(documented.group(1)))
				.as("docs/java-server.md says %s bound keys; the code has %s. "
						+ "Adding a key means updating the sentence.", documented.group(1), actual)
				.isEqualTo(actual);
	}

	@Test
	@DisplayName("docs/java-server.md states the number of chat keys that actually exist")
	void documentedChatCountMatches() throws IOException {
		int actual = boundLeafKeys(CHAT_SOURCE);
		Matcher documented = Pattern.compile("(\\d+) chat keys").matcher(Files.readString(DOC));

		assertThat(documented.find()).as("the doc must state a chat key count at all").isTrue();
		assertThat(Integer.parseInt(documented.group(1)))
				.as("docs/java-server.md says %s chat keys; the code has %s.",
						documented.group(1), actual)
				.isEqualTo(actual);
	}

	@Test
	@DisplayName("docs/java-server.md states the number of tools that are actually advertised")
	void documentedToolCountMatches() throws IOException {
		// The same rot as the key count, and it had already happened: the doc said ten while
		// thirteen were advertised, because ten is the number that carry over a CLI subcommand and
		// three answer questions the CLI never had. A specific number is believed precisely because
		// it is specific.
		long declared = Files.walk(Path.of("src/main/java/capital/scalable/agent/mcp"))
				.filter(p -> p.toString().endsWith(".java"))
				.flatMap(p -> {
					try {
						return Pattern.compile("@McpTool\\(name = \"([a-z_]+)\"")
								.matcher(Files.readString(p)).results();
					}
					catch (IOException ex) {
						throw new UncheckedIOException(ex);
					}
				})
				.map(m -> m.group(1)).distinct().count();

		Matcher documented = Pattern.compile("(\\w+) MCP tools").matcher(Files.readString(DOC));
		assertThat(documented.find()).as("the doc must state a tool count").isTrue();
		assertThat(documented.group(1).toLowerCase(Locale.ROOT))
				.as("docs/java-server.md says %s MCP tools; %s are declared",
						documented.group(1), declared)
				.isEqualTo(numberWord(declared));
	}

	private static String numberWord(long n) {
		return switch ((int) n) {
			case 10 -> "ten";
			case 11 -> "eleven";
			case 12 -> "twelve";
			case 13 -> "thirteen";
			case 14 -> "fourteen";
			case 15 -> "fifteen";
			case 16 -> "sixteen";
			case 17 -> "seventeen";
			case 18 -> "eighteen";
			// Falls through to digits rather than guessing: a doc that says "18" and a count that
			// says 18 still agree, which is the property being checked.
			default -> String.valueOf(n);
		};
	}
}
