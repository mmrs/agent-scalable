package capital.scalable.agent.chat.service;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.usage.service.UsageRecorderService;

/**
 * The contract, run against Claude Code's envelope: {@code result}, {@code session_id},
 * {@code is_error}, {@code --resume}, and "No conversation found" on a refused resume.
 */
class ClaudeBackendContractTest extends BackendContractTest {

	@Override
	protected AnswerBackendService backend(Path cli, Duration answerTimeout,
			UsageRecorderService usage) {
		ChatProperties properties = new ChatProperties(true, "claude",
				// The fakes are bash scripts that pipe through `cat` and `sleep`; nothing else.
				Map.of("claude", new ChatProperties.ProviderProperties("claude", cli.toString(),
						"claude-haiku-4-5-20251001", List.of("bash", "cat", "sleep"), List.of(), List.of())),
				false, "html", true, Duration.ofMinutes(5), Duration.ZERO, false, Duration.ofDays(30),
				Duration.ofSeconds(30), answerTimeout, Duration.ofHours(8), Duration.ofSeconds(10),
				Duration.ofSeconds(5), Duration.ofMinutes(5), 0, Duration.ZERO, "token", "4242",
				"playbooks",
				new ChatProperties.DatabaseProperties(""));
		return new ClaudeBackendService(properties, Path.of("."), usage);
	}

	@Override
	protected String envelope(String text, String resumeId, int tokensIn, int tokensOut) {
		return "{\"result\":\"" + text + "\",\"session_id\":\"" + resumeId + "\","
				+ "\"usage\":{\"input_tokens\":" + tokensIn + ",\"output_tokens\":" + tokensOut
				+ "},\"total_cost_usd\":0.001}";
	}

	@Override
	protected String errorEnvelope(String message) {
		return "{\"result\":\"" + message + "\",\"is_error\":true}";
	}

	/** Claude Code fails a dead resume: exit 1, the refusal on stderr, nothing on stdout. */
	@Override
	protected String refusedResumeScript() {
		return "case \"$*\" in *--resume*) "
				+ "echo \"No conversation found with session ID: gone-id\" >&2; exit 1;; esac\n";
	}

	@Override
	protected int runsForRefusedResume() {
		return 2;
	}
}
