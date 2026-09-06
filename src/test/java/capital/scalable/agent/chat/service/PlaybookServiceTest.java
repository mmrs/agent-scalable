package capital.scalable.agent.chat.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The routing table and the playbooks cannot disagree, because one is read from the other.
 */
class PlaybookServiceTest {

	private static final List<String> SHIPPED =
			List.of("instruct", "market-report", "portfolio", "portfolio-report", "research");

	private final PlaybookService shipped = new PlaybookService(Path.of("playbooks"));

	@Test
	@DisplayName("the shipped playbooks all parse, with a name matching the file and a description")
	void shippedPlaybooksParse() {
		List<PlaybookService.Playbook> all = this.shipped.all();

		assertThat(all).extracting(PlaybookService.Playbook::name)
				.containsExactlyElementsOf(SHIPPED);
		assertThat(all).allSatisfy(playbook -> {
			assertThat(playbook.description()).as(playbook.name()).hasSizeGreaterThan(40);
			assertThat(playbook.text()).startsWith("---\nname: " + playbook.name() + "\n");
		});
	}

	@Test
	@DisplayName("a playbook is fetched by name, and an unknown name is empty rather than guessed")
	void fetchByName() {
		assertThat(this.shipped.get("research")).isPresent()
				.get().extracting(PlaybookService.Playbook::text).asString()
				.contains("# Answer a research question");
		assertThat(this.shipped.get("resaerch")).isEmpty();
	}

	@Test
	@DisplayName("a playbook without frontmatter fails loudly, naming the file")
	void missingFrontmatterIsNamed(@TempDir Path directory) throws Exception {
		Files.writeString(directory.resolve("broken.md"), "# No frontmatter here\n");

		assertThatThrownBy(() -> new PlaybookService(directory).all())
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("broken.md");
	}

	@Test
	@DisplayName("a playbook whose frontmatter lacks a description fails naming the key")
	void missingDescriptionIsNamed(@TempDir Path directory) throws Exception {
		Files.writeString(directory.resolve("terse.md"), "---\nname: terse\n---\n# Terse\n");

		assertThatThrownBy(() -> new PlaybookService(directory).all())
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("description");
	}
}
