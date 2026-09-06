package capital.scalable.agent.chat.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The playbooks the chat model follows, read from their one source.
 *
 * <p>Each is a markdown file with YAML frontmatter — {@code name} and {@code description} — the
 * same file Claude Code loads as a skill through a link. A CLI that cannot load them reaches the
 * same text through {@code playbook_list} and {@code playbook_get}.
 */
public class PlaybookService {

	/** One playbook: its frontmatter, and the whole file the model is to follow. */
	public record Playbook(String name, String description, String text) {
	}

	private final Path directory;

	public PlaybookService(Path directory) {
		this.directory = directory;
	}

	/** Every playbook, by name. Read on each call: the files are the source, not a cache. */
	public List<Playbook> all() {
		try (Stream<Path> files = Files.list(this.directory)) {
			// Ordered by name, not file name: "portfolio-report.md" sorts before "portfolio.md"
			// because '-' precedes '.', and a table that lists them that way reads as a typo.
			return files.filter(file -> file.toString().endsWith(".md"))
					.map(PlaybookService::read)
					.sorted(Comparator.comparing(Playbook::name))
					.toList();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("the playbooks directory could not be read: "
					+ this.directory, ex);
		}
	}

	public Optional<Playbook> get(String name) {
		return all().stream().filter(playbook -> playbook.name().equals(name)).findFirst();
	}


	private static Playbook read(Path file) {
		String text;
		try {
			text = Files.readString(file);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("playbook unreadable: " + file, ex);
		}
		String frontmatter = frontmatterOf(text, file);
		return new Playbook(field(frontmatter, "name", file), field(frontmatter, "description", file),
				text);
	}

	/** The block between the opening and closing {@code ---} lines. */
	private static String frontmatterOf(String text, Path file) {
		if (!text.startsWith("---\n")) {
			throw new IllegalStateException("playbook without frontmatter: " + file);
		}
		int end = text.indexOf("\n---", 4);
		if (end < 0) {
			throw new IllegalStateException("playbook frontmatter never closes: " + file);
		}
		return text.substring(4, end);
	}

	private static String field(String frontmatter, String key, Path file) {
		for (String line : frontmatter.split("\n")) {
			if (line.startsWith(key + ":")) {
				String value = line.substring(key.length() + 1).strip();
				if (!value.isEmpty()) {
					return value;
				}
			}
		}
		throw new IllegalStateException("playbook " + file + " declares no " + key);
	}

}
