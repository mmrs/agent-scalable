package capital.scalable.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every tunable under {@code agent:} is described somewhere in {@code docs/}.
 *
 * <p>Configuration is the source of every threshold, cooldown and window, so a setting nobody
 * documented is one nobody can find. Twenty-two had accumulated by 09.2026 with nothing
 * failing.
 *
 * <p>Any file under {@code docs/} counts, not the reference alone: the cron settings are
 * described in {@code scheduling.md}, beside the schedule they drive.
 */
class EverySettingIsDocumentedTest {

	/** What stays in yaml, and the seed every other tunable ships in. */
	private static final List<Path> CONFIG = List.of(Path.of("src/main/resources/application.yaml"),
			Path.of("src/main/resources/settings-seed.yaml"));

	private static final Path DOCS = Path.of("docs");

	/** A leaf is a key with a value on the same line; a parent carries only nested keys. */
	private static final Pattern KEY = Pattern.compile("^(\\s*)([a-z][a-z0-9-]*):(.*)$");

	private static List<String> leafSettings() throws IOException {
		List<String> found = new ArrayList<>();
		List<String> stack = new ArrayList<>();
		boolean inAgent = false;
		List<String> lines = new ArrayList<>();
		for (Path file : CONFIG) {
			lines.addAll(Files.readAllLines(file, StandardCharsets.UTF_8));
		}
		for (String line : lines) {
			if (line.isBlank() || line.strip().startsWith("#")) {
				continue;
			}
			Matcher matcher = KEY.matcher(line);
			if (!matcher.matches()) {
				continue;
			}
			int indent = matcher.group(1).length();
			String key = matcher.group(2);
			String value = matcher.group(3).strip();
			if (indent == 0) {
				inAgent = "agent".equals(key);
				stack.clear();
				continue;
			}
			if (!inAgent) {
				continue;
			}
			int depth = indent / 2 - 1;
			while (stack.size() > depth) {
				stack.remove(stack.size() - 1);
			}
			stack.add(key);
			if (!value.isEmpty() && !value.startsWith("#")) {
				found.add(key);
			}
		}
		return found;
	}

	private static String documentation() throws IOException {
		try (var files = Files.list(DOCS)) {
			StringBuilder all = new StringBuilder();
			for (Path file : files.filter(f -> f.toString().endsWith(".md")).toList()) {
				all.append(Files.readString(file, StandardCharsets.UTF_8));
			}
			return all.toString();
		}
	}

	@Test
	@DisplayName("no setting reaches the file without reaching the documentation")
	void everySettingIsNamedInTheDocumentation() throws IOException {
		String documented = documentation();

		List<String> undocumented = leafSettings().stream()
				.filter(setting -> !documented.contains(setting))
				.distinct()
				.toList();

		assertThat(undocumented)
				.as("settings in application.yaml or the seed with no mention anywhere under docs/")
				.isEmpty();
	}

	@Test
	@DisplayName("the scan reads the real file, so an empty result cannot pass as a clean one")
	void theScanFindsSettings() throws IOException {
		assertThat(Objects.requireNonNull(leafSettings()))
				.as("a parser that silently found nothing would make the test above vacuous")
				.hasSizeGreaterThan(80);
	}
}
