package capital.scalable.agent.mcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Each playbook exists as exactly one file, and every route a CLI loads it by is that file.
 *
 * <p>Claude Code reads {@code .claude/skills/<name>/SKILL.md} and agy's child is pointed at
 * {@code .agents/skills/<name>/SKILL.md}; the server serves {@code playbooks/<name>.md} to any
 * CLI with no skills mechanism at all.
 *
 * <p>Two files with the same text drift the day one is edited, and nothing notices until a
 * chat answer follows the stale copy.
 *
 * <p>So the skill path is a link, and this fails the build the moment it is a copy instead.
 */
class PlaybooksHaveOneSourceTest {

	private static final Path PLAYBOOKS = Path.of("playbooks");

	/** Every tree a CLI loads skills from: Claude Code's, and the one agy's child is pointed at. */
	private static final List<Path> SKILL_TREES =
			List.of(Path.of(".claude", "skills"), Path.of(".agents", "skills"));

	/** The playbooks the chat model follows, by name — the same five the skills test guards. */
	private static final List<String> PLAYBOOK_NAMES =
			List.of("instruct", "market-report", "portfolio", "portfolio-report", "research");

	@Test
	@DisplayName("every playbook is one regular file under playbooks/, with frontmatter")
	void playbooksExistOnce() throws IOException {
		for (String name : PLAYBOOK_NAMES) {
			Path playbook = PLAYBOOKS.resolve(name + ".md");
			assertThat(playbook).as("%s is missing", playbook).isRegularFile();
			assertThat(Files.readString(playbook))
					.as("%s must carry the frontmatter a skill loader reads", playbook)
					.startsWith("---\nname: " + name + "\n");
		}
	}

	@Test
	@DisplayName("every skill path is a link to the playbook, never a copy of it")
	void skillPathIsALink() throws IOException {
		// Both CLIs load skills as <name>/SKILL.md with frontmatter, so one file serves both and
		// each tree is only a set of pointers. A second copy would drift the day one is edited.
		for (Path tree : SKILL_TREES) {
			for (String name : PLAYBOOK_NAMES) {
				Path skill = tree.resolve(name).resolve("SKILL.md");
				assertThat(skill).as("%s is missing", skill).exists();
				assertThat(Files.isSymbolicLink(skill))
						.as("%s is a copy; a copy can diverge, a link cannot", skill)
						.isTrue();
				// Relative, so the link survives a clone into any directory.
				assertThat(skill.getParent().resolve(Files.readSymbolicLink(skill)).normalize())
						.as("%s must resolve into playbooks/", skill)
						.isEqualTo(PLAYBOOKS.resolve(name + ".md"));
			}
		}
	}

	@Test
	@DisplayName("no other file under playbooks/ is unaccounted for, and none is duplicated")
	void nothingElseUnderPlaybooks() throws IOException {
		try (Stream<Path> files = Files.list(PLAYBOOKS)) {
			List<String> names = files.map(p -> p.getFileName().toString()).sorted().toList();
			assertThat(names)
					.as("playbooks/ holds exactly the five playbooks; a new one is added here too")
					.containsExactlyElementsOf(
							PLAYBOOK_NAMES.stream().map(n -> n + ".md").sorted().toList());
		}
	}
}
