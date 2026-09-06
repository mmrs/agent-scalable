package capital.scalable.agent.chat.service;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import capital.scalable.agent.usage.service.UsageRecorderService;

/**
 * The contract, run against agy's envelope: {@code response}, {@code conversation_id},
 * {@code status}/{@code error}, {@code --conversation} — and a dead conversation id ignored
 * rather than refused, so lost continuity costs one run and shows only in the id handed back.
 */
class AntigravityBackendContractTest extends BackendContractTest {

	@Override
	protected AnswerBackendService backend(Path cli, Duration answerTimeout,
			UsageRecorderService usage) {
		return new AntigravityBackendService(cli.toString(), "gemini-3.8-flash", List.of(), false,
				answerTimeout, Path.of("."), usage,
				// The fakes are bash scripts that pipe through `cat` and `sleep`; nothing else.
				AntigravityBackendService.environmentFor(cli.toString(),
						List.of("bash", "cat", "sleep")));
	}

	@Override
	protected String envelope(String text, String resumeId, int tokensIn, int tokensOut) {
		return "{\"conversation_id\":\"" + resumeId + "\",\"status\":\"SUCCESS\",\"response\":\""
				+ text + "\",\"num_turns\":1,\"usage\":{\"input_tokens\":" + tokensIn
				+ ",\"output_tokens\":" + tokensOut + ",\"thinking_tokens\":1,\"cache_read_tokens\":0,"
				+ "\"total_tokens\":" + (tokensIn + tokensOut) + "}}";
	}

	@Override
	protected String errorEnvelope(String message) {
		return "{\"conversation_id\":\"\",\"status\":\"ERROR\",\"response\":\"\",\"error\":\""
				+ message + "\",\"num_turns\":0}";
	}

	/** agy ignores the flag and answers fresh, exit 0 — the script prints its envelope regardless. */
	@Override
	protected String refusedResumeScript() {
		return "";
	}

	@Override
	protected int runsForRefusedResume() {
		return 1;
	}
}
