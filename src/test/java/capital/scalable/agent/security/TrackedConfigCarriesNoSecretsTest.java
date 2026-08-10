package capital.scalable.agent.security;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * No tracked configuration file carries a credential.
 *
 * <p>The rule exists as prose in three places — `application-prod.yaml`'s header, the
 * `agent.yaml` header, and the gitignore comment — and prose is how it erodes: the day someone
 * adds the Atlas URI to the tracked profile "for convenience", every clone and every built jar
 * carries the password, and git history keeps it after the revert. `secret/{dev,prod}.yaml` and the
 * environment are the two homes; this test is what makes the third one impossible to reach
 * quietly.
 *
 * <p>Patterns are deliberately narrow — URL userinfo (`scheme://user:pass@`) and the Atlas
 * scheme — because a broad "looks random" heuristic would false-positive on ISINs and date
 * patterns, and a guard that cries wolf gets deleted.
 */
class TrackedConfigCarriesNoSecretsTest {

	private static final Path RESOURCES = Path.of("src/main/resources");

	/** scheme://anything:anything@ — credentials in a URL, however the scheme is spelled. */
	private static final Pattern USERINFO = Pattern.compile("[a-z+]+://[^/\\s\"]+:[^/\\s\"]+@");

	private static final Pattern ATLAS = Pattern.compile("mongodb\\+srv://");

	private static List<Path> trackedConfig() throws IOException {
		try (Stream<Path> files = Files.walk(RESOURCES)) {
			return files.filter(p -> p.toString().endsWith(".yaml")).toList();
		}
	}

	@Test
	@DisplayName("no yaml resource contains URL credentials or an Atlas URI")
	void noCredentialShapes() throws IOException {
		List<String> offending = new ArrayList<>();
		for (Path file : trackedConfig()) {
			String text = Files.readString(file);
			// Comment lines may legitimately *show* the shape as documentation.
			String code = text.lines().filter(l -> !l.strip().startsWith("#"))
					.reduce("", (a, b) -> a + "\n" + b);
			if (USERINFO.matcher(code).find() || ATLAS.matcher(code).find()) {
				offending.add(file.getFileName().toString());
			}
		}
		assertThat(offending)
				.as("a credential shape in a tracked file ends up in git history and the jar:%n  %s",
						String.join("%n  ", offending))
				.isEmpty();
	}

	@Test
	@DisplayName("the scan sees the files it claims to guard")
	void scanIsNotVacuous() throws IOException {
		assertThat(trackedConfig()).extracting(p -> p.getFileName().toString())
				.contains("application-prod.yaml", "application-dev.yaml", "application.yaml");
	}

	@Test
	@DisplayName("the patterns match what they exist to catch")
	void patternsMatchTheThreat() {
		assertThat(USERINFO.matcher("uri: mongodb://app:hunter2@cluster.example.net/db").find()).isTrue();
		assertThat(ATLAS.matcher("uri: mongodb+srv://cluster0.example.mongodb.net").find()).isTrue();
		// ...and not the legitimate dev value.
		assertThat(USERINFO.matcher("uri: mongodb://localhost:27017/agent-scalable").find()).isFalse();
	}
}
