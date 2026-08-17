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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.model.UsageSpend;
import capital.scalable.agent.usage.service.UsageRecorderService;

import static org.assertj.core.api.Assertions.assertThat;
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
		return new ChatProperties(true, "claude", "claude-haiku-4-5-20251001", redact, "html", true,
				Duration.ofMinutes(5), Duration.ZERO, false,
				Duration.ofDays(30),
				Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofSeconds(10),
				Duration.ofSeconds(5), Duration.ofMinutes(5), 0, Duration.ZERO, "token", "4242",
				new ChatProperties.ClaudeProperties(command, extraArgs));
	}

	private static ClaudeBackendService backend(ChatProperties properties) {
		return new ClaudeBackendService(properties, Path.of("."),
				UsageRecorderService.inMemory(Clock.systemUTC()));
	}

	@Test
	@DisplayName("the extra arguments stay last, after every flag the agent sets")
	void extraArgumentsComeLast() {
		List<String> command = backend(properties(true,
				List.of("--allowedTools", "Read", "WebSearch"))).command("how am I doing?");

		// The whole vector is one shell string, so position is checked within it.
		String script = command.get(command.size() - 1);
		assertThat(script).contains("--allowedTools");
		assertThat(script.indexOf("--allowedTools"))
				.as("--allowedTools is variadic; anything after it is swallowed as a tool name")
				.isGreaterThan(script.indexOf("--output-format"));
		assertThat(script.indexOf("--allowedTools")).isGreaterThan(script.indexOf("--model"));
	}

	@Test
	@DisplayName("the question is quoted, so it cannot become part of the command")
	void questionIsQuoted() {
		String script = last(backend(properties(true, List.of()))
				.command("'; touch /tmp/pwned; echo '"));

		assertThat(script).doesNotContain("; touch /tmp/pwned; echo ;");
		assertThat(script).contains("'\\''");   // the shell-escaped single quote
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
		assertThat(last(backend(properties(true, List.of())).command("hi")))
				.contains("claude-haiku-4-5-20251001");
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
				.answer("how am I doing?");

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
				.answer("how am I doing?");

		assertThat(recorder.countFor(LocalDate.now(clock), UsageKind.API))
				.isEqualTo(1);
		assertThat(recorder.spendFor(LocalDate.now(clock)).isEmpty()).isTrue();
	}

	/** A stand-in for the CLI that prints one fixed envelope and exits. */
	private static Path fakeClaude(String envelope) {
		try {
			Path script = Files.createTempFile("fake-claude-", ".sh");
			Files.writeString(script,
					"#!/bin/bash\ncat <<'ENVELOPE'\n" + envelope + "\nENVELOPE\n");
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
