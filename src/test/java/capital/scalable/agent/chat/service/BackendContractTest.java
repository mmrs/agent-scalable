package capital.scalable.agent.chat.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.service.UsageRecorderService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The behaviour every chat backend shares, run against each one through a fake CLI on a temp
 * PATH — the process handling included, because timeouts, orphans, envelopes and stderr are
 * exactly where CLIs differ and a mock would erase them.
 *
 * <p>A subclass says how its CLI spells an answer envelope, a failure, and a refused resume —
 * or that it does not resume at all — and nothing else. A backend that cannot pass this is not
 * registered.
 */
abstract class BackendContractTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"),
			ZoneOffset.UTC);

	/** The backend under test, running the given script as its CLI with the given ceiling. */
	protected abstract AnswerBackendService backend(Path cli, Duration answerTimeout,
			UsageRecorderService usage);

	/** A successful envelope carrying this text, this resume id and these token figures. */
	protected abstract String envelope(String text, String resumeId, int tokensIn, int tokensOut);

	/** An envelope the CLI uses to report a failure inside a run that still exits 0. */
	protected abstract String errorEnvelope(String message);

	/**
	 * A bash fragment doing what this CLI does when asked to resume a conversation it no longer
	 * has — fail and say so, or ignore the flag. Runs before the envelope is printed.
	 */
	protected abstract String refusedResumeScript();

	/** How many runs a refused resume costs: two for a CLI that fails it, one for one that ignores it. */
	protected abstract int runsForRefusedResume();

	/**
	 * Whether this CLI can continue a conversation at all.
	 *
	 * <p>A backend that declares it cannot is never handed a pointer: {@code ChatPollerService}
	 * reads {@code capabilities().resumes()} before it reads the store.
	 *
	 * <p>So the contract checks the opposite behaviour for one — an id offered anyway must be
	 * ignored, not half-honoured.
	 */
	protected boolean resumes() {
		return true;
	}

	@Test
	@DisplayName("a run past the ceiling is killed — the CLI itself, not a wrapper around it")
	void timeoutKillsTheRun() throws Exception {
		Path pid = Files.createTempFile("contract-pid-", ".txt");
		Path cli = script("#!/bin/bash\necho $$ > " + pid + "\nsleep 30\n");

		assertThatThrownBy(() -> backend(cli, Duration.ofMillis(500), recorder()).answer("hi", null))
				.isInstanceOf(BackendException.class)
				.hasMessageContaining("longer than");

		long child = Long.parseLong(Files.readString(pid).strip());
		// A little grace for the kill to land; then the process the script ran as must be gone.
		Thread.sleep(200);
		assertThat(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false))
				.as("the killed process must be the CLI, not a shell that left it orphaned")
				.isFalse();
	}

	@Test
	@DisplayName("a refused resume degrades to a fresh answer, marked degraded, at the CLI's own cost")
	void refusedResumeDegrades() throws Exception {
		Path calls = Files.createTempFile("contract-calls-", ".log");
		Path cli = script("#!/bin/bash\necho x >> " + calls + "\n"
				+ refusedResumeScript()
				+ "cat <<'EOF'\n" + envelope("answered fresh", "new-id", 10, 5) + "\nEOF\n");

		AnswerBackendService.Answer answer =
				backend(cli, Duration.ofSeconds(10), recorder()).answer("follow-up?", "gone-id");

		if (!resumes()) {
			// One run, and no pointer handed back: a backend that cannot resume must not return
			// an id the caller would store and offer again, nor report a continuity it never had.
			assertThat(answer.text()).isEqualTo("answered fresh");
			assertThat(answer.resumeId()).as("no id is claimed by a backend that cannot resume")
					.isNull();
			assertThat(answer.degraded()).as("nothing was lost, so nothing is degraded").isFalse();
			assertThat(Files.readAllLines(calls)).hasSize(1);
			assertThat(backend(cli, Duration.ofSeconds(10), recorder()).capabilities().resumes())
					.as("the declaration and the behaviour must agree").isFalse();
			return;
		}
		assertThat(answer.text()).isEqualTo("answered fresh");
		assertThat(answer.degraded()).as("lost continuity reaches the audit record").isTrue();
		assertThat(answer.resumeId()).as("the fallback's own id is the one to continue from")
				.isEqualTo("new-id");
		assertThat(Files.readAllLines(calls)).hasSize(runsForRefusedResume());
	}

	@Test
	@DisplayName("a failure unrelated to resuming is final on the first attempt")
	void unrelatedFailureIsFinal() throws Exception {
		Path calls = Files.createTempFile("contract-calls-", ".log");
		Path cli = script("#!/bin/bash\necho x >> " + calls + "\necho \"model unavailable\" >&2\n"
				+ "exit 1\n");

		assertThatThrownBy(() -> backend(cli, Duration.ofSeconds(10), recorder())
				.answer("follow-up?", "gone-id"))
				.isInstanceOf(BackendException.class)
				.hasMessageContaining("model unavailable");
		assertThat(Files.readAllLines(calls)).as("no second run for the same error").hasSize(1);
	}

	@Test
	@DisplayName("a failure reported inside the envelope is a failure, never the answer")
	void inEnvelopeFailureIsAFailure() throws Exception {
		Path cli = script("#!/bin/bash\ncat <<'EOF'\n" + errorEnvelope("rate limited") + "\nEOF\n");

		assertThatThrownBy(() -> backend(cli, Duration.ofSeconds(10), recorder()).answer("hi", null))
				.isInstanceOf(BackendException.class);
	}

	@Test
	@DisplayName("a failed exit is a failure even when the CLI printed text")
	void failedExitWithTextIsAFailure() throws Exception {
		Path cli = script("#!/bin/bash\necho \"Not logged in\"\nexit 1\n");

		assertThatThrownBy(() -> backend(cli, Duration.ofSeconds(10), recorder()).answer("hi", null))
				.isInstanceOf(BackendException.class)
				.hasMessageContaining("Not logged in");
	}

	@Test
	@DisplayName("a successful run's tokens reach the day's tally")
	void tokensAreRecorded() throws Exception {
		UsageRecorderService recorder = recorder();
		Path cli = script("#!/bin/bash\ncat <<'EOF'\n" + envelope("fine", "id-1", 900, 40) + "\nEOF\n");

		backend(cli, Duration.ofSeconds(10), recorder).answer("hi", null);

		assertThat(recorder.countFor(LocalDate.now(CLOCK), UsageKind.API)).isEqualTo(1);
		assertThat(recorder.spendFor(LocalDate.now(CLOCK)).tokensIn()).isEqualTo(900);
	}

	@Test
	@DisplayName("a run that reached no model books nothing")
	void noModelNoRecord() throws Exception {
		UsageRecorderService recorder = recorder();
		Path cli = script("#!/bin/bash\necho \"model unavailable\" >&2\nexit 1\n");

		assertThatThrownBy(() -> backend(cli, Duration.ofSeconds(10), recorder).answer("hi", null))
				.isInstanceOf(BackendException.class);
		assertThat(recorder.countFor(LocalDate.now(CLOCK), UsageKind.API)).isZero();
	}

	@Test
	@DisplayName("a denial the agent's own hook wrote is a refusal, even when the envelope is clean")
	void hookDenialIsARefusal() throws Exception {
		// A hook that hard-blocks leaves the CLI's envelope clean; the hook records it instead,
		// one tool name per line, in the file the run names for it.
		Path cli = script("#!/bin/bash\necho run_command >> \"$" + CliBackendService.DENIAL_LOG
				+ "\"\ncat <<'EOF'\n" + envelope("done, mostly", "id-3", 1, 1) + "\nEOF\n");

		AnswerBackendService.Answer answer =
				backend(cli, Duration.ofSeconds(10), recorder()).answer("do the thing", null);

		assertThat(answer.refusals()).containsExactly("run_command");
		assertThat(answer.text()).isEqualTo("done, mostly");
	}

	@Test
	@DisplayName("the child cannot resolve the broker executable")
	void brokerIsUnreachableFromTheChild() throws Exception {
		// The fake CLI reports what `sc` resolves to on the PATH it was given: nothing.
		Path cli = script("#!/bin/bash\nfound=$(command -v sc 2>/dev/null || echo none)\n"
				+ "cat <<EOF\n" + envelope("sc=$found", "id-2", 1, 1) + "\nEOF\n");

		AnswerBackendService.Answer answer =
				backend(cli, Duration.ofSeconds(10), recorder()).answer("where is sc?", null);

		assertThat(answer.text()).isEqualTo("sc=none");
	}

	protected static UsageRecorderService recorder() {
		return UsageRecorderService.inMemory(CLOCK);
	}

	protected static Path script(String body) {
		try {
			Path script = Files.createTempFile("contract-cli-", ".sh");
			Files.writeString(script, body);
			assertThat(script.toFile().setExecutable(true)).isTrue();
			script.toFile().deleteOnExit();
			return script;
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
