package capital.scalable.agent.chat.service;

import java.time.ZoneOffset;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.model.UsageSpend;
import capital.scalable.agent.usage.service.UsageRecorderService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.data.Offset.offset;

/**
 * How the headless model is invoked.
 *
 * <p>Two of these guard mistakes that produce a working-looking bot which answers badly: flags
 * placed after {@code --allowedTools}, which swallows them, and a redaction clause that silently
 * stops being appended so euro amounts start arriving on a lock screen.
 */
class ClaudeBackendServiceTest {

	private static ChatProperties properties(boolean redact, List<String> extraArgs) {
		return properties(redact, extraArgs, "claude");
	}

	private static ChatProperties properties(boolean redact, List<String> extraArgs,
			String command) {
		return new ChatProperties(true, "claude",
				// The fakes are bash scripts that pipe through `cat`; nothing else is allowed.
				Map.of("claude", new ChatProperties.ProviderProperties("claude", command,
						"claude-haiku-4-5-20251001", List.of("bash", "cat"), extraArgs, List.of())),
				redact, "html", true,
				Duration.ofMinutes(5), Duration.ZERO, false,
				Duration.ofDays(30),
				Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofHours(8),
				Duration.ofSeconds(10),
				Duration.ofSeconds(5), Duration.ofMinutes(5), "token", "4242",
				"playbooks",
				new ChatProperties.DatabaseProperties(""));
	}

	@Test
	@DisplayName("the child's MCP servers come from one file, strictly, and the allow-list still ends the vector")
	void mcpConfigIsStrictAndPrecedesTheAllowList() {
		ChatProperties properties = properties(true, List.of("--allowedTools", "Read"));
		List<String> command = new ClaudeBackendService(properties.defaultProviderSettings(),
				properties, Path.of("."), UsageRecorderService.inMemory(Clock.systemUTC()),
				new ChildEnvironmentService("claude", List.of()),
				List.of(Path.of("/tmp/.mcp.json"), Path.of("/tmp/chat-database.json")))
				.command("hi", null);

		assertThat(command).containsSequence("--mcp-config", "/tmp/.mcp.json",
				"/tmp/chat-database.json", "--strict-mcp-config");
		assertThat(command.indexOf("--strict-mcp-config")).isLessThan(command.indexOf("--allowedTools"));
		assertThat(command.subList(command.indexOf("--allowedTools"), command.size()))
				.containsExactly("--allowedTools", "Read");
	}

	private static ClaudeBackendService backend(ChatProperties properties) {
		return new ClaudeBackendService(properties, Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC()));
	}

	@Test
	@DisplayName("the extra arguments stay last, after every flag the agent sets")
	void extraArgumentsComeLast() {
		List<String> command = backend(properties(true,
				List.of("--allowedTools", "Read", "WebSearch"))).command("how am I doing?", null);

		assertThat(command).contains("--allowedTools");
		assertThat(command.indexOf("--allowedTools"))
				.as("--allowedTools is variadic; anything after it is swallowed as a tool name")
				.isGreaterThan(command.indexOf("--output-format"))
				.isGreaterThan(command.indexOf("--model"));
		assertThat(command.subList(command.indexOf("--allowedTools"), command.size()))
				.containsExactly("--allowedTools", "Read", "WebSearch");
	}

	@Test
	@DisplayName("the question is never an argument — no shell, and no CLI option parser, to read it as a command")
	void questionIsNeverAnArgument() {
		ClaudeBackendService backend = backend(properties(true, List.of()));
		String question = "--dangerously-skip-permissions update; touch /tmp/pwned";
		List<String> command = backend.command(question, null);

		assertThat(command).noneMatch(argument -> argument.contains("pwned"));
		assertThat(command).noneMatch(argument -> argument.contains("bash"));
		assertThat(backend.stdin(question)).contains(question);
	}

	@Test
	@DisplayName("a question starting with a dash reaches the CLI whole, on stdin")
	void dashedQuestionArrivesOnStdin() {
		Path fake = script("#!/bin/bash\nq=$(cat)\nprintf '{\"result\":\"%s\"}' \"$q\"\n");

		AnswerBackendService.Answer answer = new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC())).answer("-5% on NVDA, what now?", null);

		assertThat(answer.text()).isEqualTo("-5% on NVDA, what now?");
	}

	@Test
	@DisplayName("the child's PATH is the private directory, and nothing else")
	void childSeesOnlyThePrivatePath() {
		Path fake = script("#!/bin/bash\nprintf '{\"result\":\"%s\"}' \"$PATH\"\n");

		AnswerBackendService.Answer answer = new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC())).answer("where are you?", null);

		assertThat(answer.text()).contains("agent-chat-bin-");
		assertThat(answer.text()).as("one directory, no inherited entries").doesNotContain(":");
	}

	@Test
	@DisplayName("redaction on appends the clause; redaction off does not")
	void redactionIsAppliedFromConfiguration() {
		assertThat(backend(properties(true, List.of())).systemPrompt())
				.contains("Do not include euro amounts or share counts");
		assertThat(backend(properties(false, List.of())).systemPrompt())
				.doesNotContain("Do not include euro amounts or share counts");
	}

	@Test
	@DisplayName("the standing prompt still forbids trading and forbids inventing a figure")
	void standingPromptKeepsTheHardRules() {
		String prompt = backend(properties(true, List.of())).systemPrompt();

		assertThat(prompt).contains("never place, cancel or modify an order");
		assertThat(prompt).contains("never invent or estimate one");
		assertThat(prompt).as("headless means nobody can approve anything mid-answer")
				.contains("Never ask for permission");
	}

	@Test
	@DisplayName("the model named in configuration is the model asked")
	void modelComesFromConfiguration() {
		List<String> command = backend(properties(true, List.of())).command("hi", null);

		assertThat(command.get(command.indexOf("--model") + 1))
				.isEqualTo("claude-haiku-4-5-20251001");
	}

	@Test
	@DisplayName("what an answer cost reaches the day's tally, not only the audit log")
	void tokensAndCostAreRecorded() throws Exception {
		// The gap this closes: the envelope was parsed and the figures were put on the audit
		// record, while the usage tally counted the call and nothing else — so a day of real spend
		// reported as some model calls and no tokens.
		Path fake = fakeClaude("""
				{"result":"fine, thanks","usage":{"input_tokens":9600,"output_tokens":2540,\
				"cache_read_input_tokens":1200,"cache_creation_input_tokens":300},\
				"total_cost_usd":0.0125}""");
		// Fixed, not systemUTC: the recorder stamps the ZoneOffset.UTC day while LocalDate.now() reads the
		// machine's zone, so between midnight and 02:00 Berlin the two named different days and
		// this test failed on real spend that was recorded perfectly well.
		Clock clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"),
				ZoneOffset.UTC);
		UsageRecorderService recorder = UsageRecorderService.inMemory(clock);

		AnswerBackendService.Answer answer = new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."), recorder)
				.answer("how am I doing?", null);

		assertThat(answer.text()).isEqualTo("fine, thanks");

		UsageSpend spend = recorder.spendFor(LocalDate.now(clock));
		assertThat(spend.tokensIn()).isEqualTo(9_600);
		assertThat(spend.tokensOut()).isEqualTo(2_540);
		assertThat(spend.cacheReadTokens()).isEqualTo(1_200);
		assertThat(spend.cacheWriteTokens()).isEqualTo(300);
		assertThat(spend.costUsd()).isEqualTo(0.0125, offset(1e-9));
	}

	@Test
	@DisplayName("an envelope with no accounting still counts the call")
	void unpricedAnswerStillCounts() {
		Path fake = fakeClaude("{\"result\":\"fine, thanks\"}");
		Clock clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"),
				ZoneOffset.UTC);
		UsageRecorderService recorder = UsageRecorderService.inMemory(clock);

		new ClaudeBackendService(properties(true, List.of(), fake.toString()), Path.of("."), recorder)
				.answer("how am I doing?", null);

		assertThat(recorder.countFor(LocalDate.now(clock), UsageKind.API))
				.isEqualTo(1);
		// No tokens and no dollars — and one call the tally knows it could not price.
		assertThat(recorder.spendFor(LocalDate.now(clock)).tokensIn()).isZero();
		assertThat(recorder.spendFor(LocalDate.now(clock)).costUsd()).isZero();
		assertThat(recorder.spendFor(LocalDate.now(clock)).unpricedModelCalls()).isEqualTo(1);
	}

	@Test
	@DisplayName("a resumed invocation carries --resume, before the allow-list; a fresh one does not")
	void resumeFlagIsPlacedBeforeTheAllowList() {
		ClaudeBackendService backend = backend(properties(true,
				List.of("--allowedTools", "Read", "WebSearch")));

		List<String> fresh = backend.command("follow-up?", null);
		assertThat(fresh).doesNotContain("--resume");

		List<String> resumed = backend.command("follow-up?", "sess-1234");
		assertThat(resumed).containsSequence("--resume", "sess-1234");
		assertThat(resumed.indexOf("--resume"))
				.as("--allowedTools is variadic; --resume after it would be read as a tool name")
				.isLessThan(resumed.indexOf("--allowedTools"));
	}

	@Test
	@DisplayName("the envelope's session id travels with the answer")
	void sessionIdIsParsed() {
		Path fake = fakeClaude("{\"result\":\"fine\",\"session_id\":\"sess-abc\"}");

		AnswerBackendService.Answer answer = new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC())).answer("hi", null);

		assertThat(answer.resumeId()).isEqualTo("sess-abc");
	}

	@Test
	@DisplayName("a refused resume is answered fresh, marked degraded, and only that answer is seen")
	void refusedResumeFallsBackToFresh() {
		// The stand-in refuses any resumed run the way the CLI refuses a vanished session, and
		// answers a fresh one normally.
		Path fake = script("""
				#!/bin/bash
				case "$*" in *--resume*) echo "No conversation found" >&2; exit 1;; esac
				echo '{"result":"answered fresh","session_id":"sess-new"}'
				""");

		AnswerBackendService.Answer answer = new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC()))
				.answer("follow-up?", "sess-gone");

		assertThat(answer.text()).isEqualTo("answered fresh");
		assertThat(answer.resumeId())
				.as("the fallback's own session is the one to continue from")
				.isEqualTo("sess-new");
		assertThat(answer.degraded())
				.as("the audit trail must be able to say continuity was lost")
				.isTrue();
	}

	@Test
	@DisplayName("a failure unrelated to resume is final — no second run, no doubled cost")
	void unrelatedFailureIsFinal() throws IOException {
		// A rate limit or crashed tool fails identically resumed or fresh; retrying it fresh
		// would buy a second full model run for the same error.
		Path calls = Files.createTempFile("fake-claude-calls-", ".log");
		Path fake = script("#!/bin/bash\necho x >> " + calls + "\n"
				+ "echo \"model unavailable\" >&2\nexit 1\n");

		assertThatThrownBy(() -> new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC()))
				.answer("follow-up?", "sess-gone"))
				.isInstanceOf(BackendException.class)
				.hasMessageContaining("model unavailable");

		assertThat(Files.readAllLines(calls)).as("one failure, one invocation").hasSize(1);
	}

	@Test
	@DisplayName("when the fresh retry fails too, that failure is the one reported")
	void doubleFailureSurfacesTheFreshError() throws IOException {
		Path calls = Files.createTempFile("fake-claude-calls-", ".log");
		Path fake = script("#!/bin/bash\necho x >> " + calls + "\n"
				+ "case \"$*\" in *--resume*) echo \"No conversation found\" >&2; exit 1;; esac\n"
				+ "echo \"model unavailable\" >&2\nexit 1\n");

		assertThatThrownBy(() -> new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC()))
				.answer("follow-up?", "sess-gone"))
				.isInstanceOf(BackendException.class)
				.hasMessageContaining("model unavailable");

		assertThat(Files.readAllLines(calls)).as("the refusal earned exactly one retry").hasSize(2);
	}

	@Test
	@DisplayName("an empty answer carries no resume id — a degenerate turn continues no conversation")
	void emptyAnswerCarriesNoResumeId() {
		Path fake = fakeClaude("{\"result\":\"\",\"session_id\":\"sess-abc\"}");

		AnswerBackendService.Answer answer = new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC())).answer("hi", null);

		assertThat(answer.text()).isEqualTo("(the model returned nothing)");
		assertThat(answer.resumeId())
				.as("pinning the window to an aborted turn would make the failure sticky")
				.isNull();
	}

	@Test
	@DisplayName("an is_error envelope is a failure, not an answer")
	void errorEnvelopeIsAFailure() {
		// Mid-run failures arrive as JSON on stdout with is_error set; delivering that prose as
		// the reply — session id and all — is the quietest wrong behaviour this class had.
		Path fake = fakeClaude(
				"{\"result\":\"API usage limit reached\",\"is_error\":true,\"session_id\":\"sess-x\"}");

		assertThatThrownBy(() -> new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC())).answer("hi", null))
				.isInstanceOf(BackendException.class)
				.hasMessageContaining("usage limit");
	}

	@Test
	@DisplayName("an error envelope with no result says its errors, not its raw JSON")
	void resultlessErrorSaysItsErrors() {
		Path fake = fakeClaude("{\"subtype\":\"error_during_execution\",\"is_error\":true,"
				+ "\"total_cost_usd\":0.4,\"errors\":[\"The tool server went away\"]}");

		assertThatThrownBy(() -> new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC())).answer("hi", null))
				.isInstanceOf(BackendException.class)
				.hasMessageContaining("The tool server went away")
				.hasMessageNotContaining("total_cost_usd");
	}

	@Test
	@DisplayName("an is_error refusal on a resumed run still falls back fresh")
	void errorEnvelopeRefusalFallsBack() {
		Path fake = script("""
				#!/bin/bash
				case "$*" in *--resume*)
					echo '{"result":"No conversation found with session ID: x","is_error":true}'
					exit 1;;
				esac
				echo '{"result":"answered fresh","session_id":"sess-new"}'
				""");

		AnswerBackendService.Answer answer = new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC()))
				.answer("follow-up?", "sess-gone");

		assertThat(answer.text()).isEqualTo("answered fresh");
		assertThat(answer.degraded()).isTrue();
	}

	@Test
	@DisplayName("an error envelope with no usable result is still a failure, not raw JSON")
	void errorEnvelopeWithoutResultIsAFailure() {
		// The envelope says it failed but carries no result string, which a shape fallback would
		// hand to the user as the answer — the whole JSON blob.
		Path fake = fakeClaude("{\"is_error\":true,\"subtype\":\"error_during_execution\"}");

		assertThatThrownBy(() -> new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC())).answer("hi", null))
				.isInstanceOf(BackendException.class);
	}

	@Test
	@DisplayName("a refusal whose fresh retry also fails reports the lost conversation")
	void doubleFailureReportsLostContinuity() {
		Path fake = script("""
				#!/bin/bash
				case "$*" in *--resume*) echo "No conversation found" >&2; exit 1;; esac
				echo "model unavailable" >&2
				exit 1
				""");

		BackendException thrown = catchThrowableOfType(BackendException.class,
				() -> new ClaudeBackendService(properties(true, List.of(), fake.toString()),
						Path.of("."), UsageRecorderService.inMemory(Clock.systemUTC()))
						.answer("follow-up?", "sess-gone"));

		assertThat(thrown).hasMessageContaining("model unavailable");
		assertThat(thrown.isContinuityLost())
				.as("the caller must still forget a pointer the CLI refused")
				.isTrue();
	}

	@Test
	@DisplayName("a run that reported no accounting books no API call")
	void envelopeLessFailureCountsNothing() {
		// A refusal never reaches the model; booking it as a model call would make a day of
		// failures read as a day of answers at zero cost.
		Path fake = script("#!/bin/bash\necho \"model unavailable\" >&2\nexit 1\n");
		Clock clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC);
		UsageRecorderService recorder = UsageRecorderService.inMemory(clock);

		assertThatThrownBy(() -> new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."), recorder)
				.answer("hi", null))
				.isInstanceOf(BackendException.class);

		assertThat(recorder.countFor(LocalDate.now(clock), UsageKind.API)).isZero();
	}

	/** A stand-in for the CLI that prints one fixed envelope and exits. */
	@Test
	@DisplayName("a refused tool is reported by name, from the envelope, not from the model's candour")
	void refusedToolIsReported() {
		// A tool absent from --allowedTools completes with is_error false, exit 0 and this field —
		// the answer looks whole and is not.
		Path fake = fakeClaude("""
				{"result":"UNAVAILABLE","is_error":false,"session_id":"s-1",
				 "permission_denials":[{"tool_name":"WebSearch","tool_use_id":"t1",
				 "tool_input":{"query":"today"}},{"tool_name":"WebSearch","tool_use_id":"t2"}]}""");

		AnswerBackendService.Answer answer = new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC())).answer("what day is it?", null);

		assertThat(answer.refusals()).containsExactly("WebSearch");
		assertThat(answer.text()).isEqualTo("UNAVAILABLE");
		assertThat(answer.degraded()).as("a refusal is not lost continuity").isFalse();
	}

	@Test
	@DisplayName("a clean run reports no refusal and nothing is appended")
	void cleanRunReportsNoRefusal() {
		Path fake = fakeClaude("{\"result\":\"fine, thanks\",\"session_id\":\"s-2\"}");

		AnswerBackendService.Answer answer = new ClaudeBackendService(
				properties(true, List.of(), fake.toString()), Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC())).answer("how am I doing?", null);

		assertThat(answer.refusals()).isEmpty();
		assertThat(answer.text()).isEqualTo("fine, thanks");
	}

	private static Path fakeClaude(String envelope) {
		return script("#!/bin/bash\ncat <<'ENVELOPE'\n" + envelope + "\nENVELOPE\n");
	}

	private static Path script(String body) {
		try {
			Path script = Files.createTempFile("fake-claude-", ".sh");
			Files.writeString(script, body);
			script.toFile().setExecutable(true);
			script.toFile().deleteOnExit();
			return script;
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static String last(List<String> command) {
		return command.get(command.size() - 1);
	}
}
