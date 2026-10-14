package capital.scalable.agent.chat;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A chat answer must not be able to end the broker session.
 *
 * <p>A bare {@code mcp__scalable} prefix in an allow-list pre-approves every tool this server
 * advertises, so a session-ending tool would reach chat without anyone naming it.
 *
 * <p>What this pins is the stronger property: the server advertises no session-ending tool to
 * <em>any</em> caller, so no allow-list, prefix, or CLI permission mode can hand one to chat.
 *
 * <p>The prefix check below holds even though grants are per tool today. It costs nothing, and it
 * is what keeps a later move back to prefixes from re-opening the route.
 */
class ChatCannotEndTheSessionTest extends BaseIT {

	@Autowired
	private ApplicationContext context;

	/** Every tool the booted server advertises, by the name a client sees. */
	private List<String> advertised() {
		List<String> names = new ArrayList<>();
		for (String bean : this.context.getBeanDefinitionNames()) {
			Class<?> type = this.context.getType(bean);
			if (Objects.isNull(type)) {
				continue;
			}
			for (Method method : type.getMethods()) {
				McpTool tool = method.getAnnotation(McpTool.class);
				if (Objects.nonNull(tool)) {
					names.add(tool.name().isBlank() ? method.getName() : tool.name());
				}
			}
		}
		return names;
	}

	@Test
	@DisplayName("no advertised tool ends the session, whoever is asking")
	void noToolEndsTheSession() {
		List<String> names = advertised();

		assertThat(names).as("the scan must see the real surface").isNotEmpty();
		assertThat(names).doesNotContain("broker_session_end");
		assertThat(names)
				.filteredOn(name -> name.contains("session"))
				.as("the only session tool reads the session")
				.containsExactly("broker_session_status");
	}

	@Test
	@DisplayName("the shipped allow-list never names a session-ending tool, prefix or not")
	void theRealFileNeverNamesTheRetiredTool() throws Exception {
		// The prefix is the specific thing guarded against, not just the tool name. Re-adding
		// a bare server grant would restore the hole while every listed name still looked
		// correct — exactly the change that passes an eye test.
		String shipped = Files.readString(Path.of("src/main/resources/application.yaml"));

		assertThat(shipped).doesNotContain("\"mcp__scalable__broker_session_end\"");
		// Rule 2: the read-only sign-in is the user's to ask for in a Claude Code session. No
		// chat grant may name it, in either grant form. The yaml's own comments may.
		assertThat(shipped).as("chat must never be able to start a sign-in")
				.doesNotContain("\"mcp__scalable__broker_sign_in_read_only\"")
				.doesNotContain("\"mcp(scalable/broker_sign_in_read_only)\"");
		// mcp(*) belongs here too: application.yaml's own comment calls it "everything", so it is
		// broader than either server grant below.
		assertThat(shipped).as("a bare grant pre-approves whatever the server gains next")
				.doesNotContain("\"mcp__scalable\"")
				.doesNotContain("\"mcp(scalable/*)\"")
				.doesNotContain("\"mcp(MongoDB/*)\"")
				.doesNotContain("\"mcp(*)\"");
	}
}
