package capital.scalable.agent.chat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.ChatProperties;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A chat answer must not be able to end the broker session.
 *
 * <p>Written after a session was lost with no way to tell how. The tools passed to the headless
 * model were allowed by the bare {@code mcp__scalable} prefix, which pre-approves every tool this
 * server advertises — {@code end_broker_session} included. That left "never log out on your own"
 * resting on the model's own judgement plus a {@code confirmed} flag the same model sets, for the
 * one action whose cost is access the user has to re-establish in person.
 *
 * <p>The prefix is the specific thing guarded against, not just the tool name. Re-adding
 * {@code mcp__scalable} would restore the hole while every listed name still looked correct, which
 * is exactly the change that would pass an eye test.
 */
@SpringBootTest
class ChatCannotEndTheSessionTest {

	@Autowired
	private ChatProperties chat;

	@Test
	@DisplayName("no allow-list entry grants the logout tool, by name or by prefix")
	void logoutIsUnreachableFromChat() {
		List<String> allowed = chat.claude().extraArgs();

		assertThat(allowed)
				.as("the bare prefix allows every tool the server advertises, logout among them")
				.doesNotContain("mcp__scalable");
		assertThat(allowed).doesNotContain("mcp__scalable__end_broker_session");

		// Any entry that is a prefix of the logout tool's name would allow it just as the bare
		// one did — "mcp__scalable__end" reads like a truncation and behaves like a grant.
		assertThat(allowed)
				.filteredOn(entry -> entry.startsWith("mcp__")
						&& "mcp__scalable__end_broker_session".startsWith(entry))
				.as("no entry may be a prefix of the logout tool")
				.isEmpty();
	}

	@Test
	@DisplayName("the shipped configuration is what was checked, not a test override")
	void theRealFileIsTheOneGuarded() throws Exception {
		// The property above could be satisfied by a test profile while the shipped file still
		// carried the prefix — and the shipped file is the one that runs.
		// Quoted, so the check reads list entries rather than the prose above them — the comment
		// explaining why the tool is absent names it, and must not itself trip this.
		String shipped = Files.readString(Path.of("src/main/resources/application.yaml"));

		assertThat(shipped).doesNotContain("\"mcp__scalable\"");
		assertThat(shipped).doesNotContain("\"mcp__scalable__end_broker_session\"");
	}
}
