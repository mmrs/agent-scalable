package capital.scalable.agent.chat.service;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.usage.service.UsageRecorderService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The agy adapter, held to what 1.1.27 was measured to do — not to what its docs say.
 */
class AntigravityBackendServiceTest {

	private static AntigravityBackendService backend(String command, boolean redacted) {
		return new AntigravityBackendService(command, "gemini-3.8-flash", List.of("--effort", "low"),
				redacted, Duration.ofMinutes(10), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC()),
				AntigravityBackendService.environmentFor(command, List.of("bash", "cat")));
	}

	@Test
	@DisplayName("the argument vector: print mode, JSON, the model, the agent's ceiling, then extras")
	void commandShape() {
		List<String> command = backend("agy", false).command("how am I doing?", null);

		assertThat(command.get(0)).isEqualTo("agy");
		assertThat(command).containsSequence("--output-format", "json");
		assertThat(command).containsSequence("--model", "gemini-3.8-flash");
		// Below the agent's own 600s ceiling by a margin, so the CLI reports its own timeout
		// before destroyForcibly() can replace it with the agent's generic message.
		assertThat(command).as("the CLI's ceiling expires before the agent's")
				.containsSequence("--print-timeout", "595s");
		assertThat(command.subList(command.size() - 2, command.size()))
				.containsExactly("--effort", "low");
		assertThat(command).doesNotContain("--conversation");
	}

	@Test
	@DisplayName("a resumed run names the conversation; the prompt leaves the playbooks to the skills")
	void resumeAndPrompt() {
		List<String> command = backend("agy", true).command("and the second one?", "conv-1");

		assertThat(command).containsSequence("--conversation", "conv-1");
		String prompt = command.get(command.indexOf("-p") + 1);
		assertThat(prompt).startsWith("You are the Scalable portfolio monitoring agent");
		// The child's home is pointed at the same skill tree Claude Code reads, so the playbooks
		// carry their own descriptions. Repeating them here was a table that could go stale.
		assertThat(prompt).as("the skills are selected, not listed")
				.contains("loaded as skills")
				.doesNotContain("- research: ").doesNotContain("- portfolio: ");
		assertThat(prompt).as("the MCP route stays named, for a CLI that loads no skills")
				.contains("playbook_list").contains("playbook_get");
		assertThat(prompt).as("the shared body follows the routing")
				.contains("never place, cancel or modify an order")
				.contains("Do not include euro amounts or share counts");
		assertThat(prompt).endsWith("Question: and the second one?");
	}

	@Test
	@DisplayName("the environment bypasses the keyring, so the child reads the file token store")
	void environmentBypassesKeyring() {
		assertThat(AntigravityBackendService.environmentFor("agy", List.of("bash")).environment())
				.containsEntry("DBUS_SESSION_BUS_ADDRESS", "unix:path=/nonexistent/bus");
	}

	@Test
	@DisplayName("a clean envelope: response, conversation id, tokens with thinking, no cost")
	void parsesCleanEnvelope() {
		CliBackendService.Parsed parsed = backend("agy", false).parse("""
				{"conversation_id":"c-9","status":"SUCCESS","response":"ok\\n","num_turns":1,
				 "usage":{"input_tokens":5225,"output_tokens":26,"thinking_tokens":25,
				 "cache_read_tokens":8128,"total_tokens":5251}}""");

		assertThat(parsed.text()).isEqualTo("ok");
		assertThat(parsed.resumeId()).isEqualTo("c-9");
		assertThat(parsed.isError()).isFalse();
		assertThat(parsed.refusals()).isEmpty();
		assertThat(parsed.usage().fields())
				.containsEntry(UsageRecorderService.TOKENS_IN, 5225L)
				.containsEntry(UsageRecorderService.TOKENS_OUT, 26L)
				.containsEntry(UsageRecorderService.CACHE_READ_TOKENS, 8128L)
				.containsEntry(AntigravityBackendService.THINKING_TOKENS, 25L)
				.doesNotContainKey(UsageRecorderService.COST_USD);
	}

	@Test
	@DisplayName("a denied run is not an error, and the refused action is named — whatever status says")
	void parsesDeniedEnvelope() {
		for (String status : List.of("SUCCESS", "CANCELED")) {
			CliBackendService.Parsed parsed = backend("agy", false).parse("""
					{"conversation_id":"c-1","status":"%s","response":"","num_turns":1,
					 "denied_actions":[{"action":"read_file","display_name":"ListDir"},
					 {"action":"read_file","display_name":"ViewFile"}]}""".formatted(status));

			assertThat(parsed.isError()).as(status).isFalse();
			// The category alone ("read_file") tells the reader nothing; the tools it named do.
			assertThat(parsed.refusals()).as(status)
					.containsExactly("a file or directory read (ListDir, ViewFile)");
		}
	}

	@Test
	@DisplayName("status ERROR is a failure carrying the CLI's own message")
	void parsesErrorEnvelope() {
		CliBackendService.Parsed parsed = backend("agy", false).parse("""
				{"conversation_id":"","status":"ERROR","response":"",
				 "error":"authentication failed or timed out","num_turns":0}""");

		assertThat(parsed.isError()).isTrue();
		assertThat(parsed.text()).isEqualTo("authentication failed or timed out");
	}

	@Test
	@DisplayName("a conversation the CLI ignored is lost continuity, and nothing else is")
	void continuityLostByIdMismatch() {
		AntigravityBackendService backend = backend("agy", false);
		CliBackendService.Parsed fresh = new CliBackendService.Parsed("ok",
				AnswerBackendService.Usage.NONE, "c-new", false, List.of());

		assertThat(backend.continuityLost("c-old", fresh)).isTrue();
		assertThat(backend.continuityLost("c-new", fresh)).isFalse();
		assertThat(backend.continuityLost(null, fresh)).isFalse();
		assertThat(backend.refusedResume("anything")).as("it never fails a resume").isFalse();
	}

	@Test
	@DisplayName("declares what it lacks: no cost, and refusals in the envelope")
	void declaresCapabilities() {
		AnswerBackendService.Capabilities capabilities = backend("agy", false).capabilities();

		assertThat(capabilities.resumes()).isTrue();
		assertThat(capabilities.reportsCost()).isFalse();
		assertThat(capabilities.refusals()).isEqualTo(AnswerBackendService.RefusalSignal.ENVELOPE);
	}
}
