package capital.scalable.agent.config;

import java.util.Locale;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
		Path.of("src/main/java/capital/scalable/agent/config/PriceProperties.java"),
	};

	/**
	 * Counted separately from the rest, because the doc states two numbers with different
	 * ancestries: the agent keys were ported from the retired system's config, while the chat
	 * keys never existed there — folding them together would blur what each count vouches for.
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
	@DisplayName("every doc stating a tool count states the number actually advertised")
	void documentedToolCountMatches() throws IOException {
		// The same rot as the key count, and it had already happened: the doc said ten while
		// thirteen were advertised, because ten is the number that carry over a CLI subcommand and
		// three answer questions the CLI never had.
		//
		// A specific number is believed precisely because it is specific.
		//
		// Every doc, not just DOC: pinning one site let commands.md, safety.md and
		// architecture.md sit at "eighteen" through six tool additions, each of them read as
		// current because nothing said otherwise.
		long declared = declaredTools();
		List<Path> stale = new ArrayList<>();

		for (Path doc : docsStatingAToolCount()) {
			Matcher documented = Pattern.compile("([\\w-]+) MCP tools").matcher(Files.readString(doc));
			while (documented.find()) {
				String said = documented.group(1).toLowerCase(Locale.ROOT);
				// "the MCP tools" is prose, not a claim about how many. Only a token that is
				// already a number is held to being the right one — the alternative is a rule
				// that forbids the phrase in a sentence that never counted anything.
				if (!isNumber(said)) {
					continue;
				}
				if (!said.equals(numberWord(declared)) && !said.equals(String.valueOf(declared))) {
					stale.add(doc);
				}
			}
		}

		assertThat(stale)
				.as("%s tools are declared; these docs say otherwise. The count is written as "
						+ "\"%s MCP tools\" or \"%s MCP tools\".",
						declared, declared, numberWord(declared))
				.isEmpty();
	}

	/**
	 * Only the docs that already commit to a number. A doc with no count is not obliged to grow
	 * one, and a rule that demanded it would be answered by deleting the sentence.
	 */
	private static List<Path> docsStatingAToolCount() throws IOException {
		try (var docs = Files.walk(Path.of("docs"))) {
			List<Path> stating = new ArrayList<>();
			for (Path doc : docs.filter(p -> p.toString().endsWith(".md")).toList()) {
				if (Files.readString(doc).contains(" MCP tools")) {
					stating.add(doc);
				}
			}
			assertThat(stating).as("no doc states a tool count at all — the check is vacuous")
					.isNotEmpty();
			return stating;
		}
	}

	private static long declaredTools() throws IOException {
		try (var sources = Files.walk(Path.of("src/main/java/capital/scalable/agent/mcp"))) {
			return sources.filter(p -> p.toString().endsWith(".java"))
					.flatMap(p -> {
						try {
							return Pattern.compile("@McpTool\\(name = \"([a-z_-]+)\"")
									.matcher(Files.readString(p)).results();
						}
						catch (IOException ex) {
							throw new UncheckedIOException(ex);
						}
					})
					.map(m -> m.group(1)).distinct().count();
		}
	}

	private static boolean isNumber(String token) {
		return token.matches("\\d+") || NUMBER_WORDS.contains(token);
	}

	private static final List<String> NUMBER_WORDS = List.of(
			"ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
			"seventeen", "eighteen", "nineteen", "twenty", "twenty-one", "twenty-two",
			"twenty-three", "twenty-four", "twenty-five", "twenty-six", "twenty-seven",
			"twenty-eight", "twenty-nine", "thirty");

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
			case 19 -> "nineteen";
			case 20 -> "twenty";
			case 21 -> "twenty-one";
			case 22 -> "twenty-two";
			case 23 -> "twenty-three";
			case 24 -> "twenty-four";
			case 25 -> "twenty-five";
			case 26 -> "twenty-six";
			case 27 -> "twenty-seven";
			case 28 -> "twenty-eight";
			case 29 -> "twenty-nine";
			case 30 -> "thirty";
			// Falls through to digits rather than guessing: a doc that says "18" and a count that
			// says 18 still agree, which is the property being checked.
			default -> String.valueOf(n);
		};
	}
}
