package capital.scalable.agent.safety;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The badge's second source of evidence is a file full of credentials, and this pins how far that
 * reaches.
 *
 * <p>{@code sc} states the session's scope once, at sign-in, and no command reports it after
 * that. Reading the session file is a deliberate trade: one class opens a file holding the
 * access, refresh and id tokens to take one string out of it.
 *
 * <p>That trade stays worth making only while it is made in exactly one place. A second reader
 * is a second chance for a token to reach a log, a badge or an artifact.
 *
 * <p>Textual rather than structural on purpose: the thing to prevent is a new class naming that
 * path at all, which no dependency rule would notice until the file was already open.
 */
class SessionFileIsReadInOnePlaceTest {

	private static final Path SOURCES = Path.of("src", "main", "java");

	/**
	 * Either of these in a production source means that class knows where the session lives.
	 *
	 * <p>The file name and the property that carries it, not the config directory: {@code
	 * BrokerException} names that directory in an install hint and opens nothing.
	 */
	private static final List<String> MARKERS = List.of("session.json", "session-file");

	/**
	 * The reader, and the configuration that hands it its path.
	 *
	 * <p>{@code PortfolioConfiguration} names the property and never opens anything; it is on the
	 * list because wiring has to say the name out loud somewhere.
	 */
	private static final Set<String> ALLOWED =
			Set.of("SessionFileModeService.java", "PortfolioConfiguration.java");

	@Test
	@DisplayName("only the session-file reader knows where the session file is")
	void oneReader() throws IOException {
		Map<String, String> offenders = new TreeMap<>();
		try (Stream<Path> sources = Files.walk(SOURCES)) {
			sources.filter(path -> path.toString().endsWith(".java"))
					.filter(path -> !ALLOWED.contains(path.getFileName().toString()))
					.forEach(path -> {
						String body = read(path);
						MARKERS.stream().filter(body::contains).findFirst()
								.ifPresent(marker -> offenders.put(path.toString(), marker));
					});
		}

		assertThat(offenders)
				.describedAs("a production class other than SessionFileModeService names the "
						+ "session file; it holds the broker tokens, and one reader is the whole "
						+ "basis on which reading it at all is acceptable")
				.isEmpty();
	}

	private static String read(Path path) {
		try {
			return Files.readString(path);
		}
		catch (IOException ex) {
			throw new IllegalStateException("could not read " + path, ex);
		}
	}
}
