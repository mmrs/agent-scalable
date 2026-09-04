package capital.scalable.agent.broker.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.exception.BrokerException;

/**
 * The only place this application runs {@code sc}.
 *
 * <p>It cannot trade: every command is checked against {@link CommandGuard} before a process
 * exists, and the API takes a command name plus typed flags, so there is no positional slot a
 * subcommand could arrive through.
 *
 * <p>It also runs with no broker at all — given a fixture directory it reads recorded envelopes
 * instead, which is what lets the engine and safety suites pass on a machine that has never seen
 * {@code sc}.
 *
 * <p>Failure is decided by the envelope, never the exit code — see {@link EnvelopeReader}.
 */
// Private as the hand-written one was: construction goes through live() and offline(), which
// decide fixture mode. A public constructor would let a caller skip that decision.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public class ScClient {

	private final String executable;

	private final CommandGuard guard;

	private final EnvelopeReader reader = new EnvelopeReader();

	private final Duration timeout;

	private final Path fixtures;

	/** Counted at the chokepoint so a new caller cannot forget to report itself. */
	private BiConsumer<String, Boolean> usage = (command, offline) -> { };

	/** Transient failures are retried; a rate limit waits far longer. Never retries a refusal. */
	private RetryPolicy retries = new RetryPolicy(1, Duration.ZERO, 1);

	/** Talks to the real CLI. */
	public static ScClient live(String executable, CommandGuard guard, Duration timeout) {
		return new ScClient(executable, guard, timeout, null);
	}

	/** Reads recorded envelopes; no process is ever created. */
	public static ScClient offline(CommandGuard guard, Path fixtures) {
		return new ScClient("sc", guard, Duration.ofSeconds(1), fixtures);
	}

	/** Attach a tally. Optional: the client works identically without one. */
	public void recordUsageWith(BiConsumer<String, Boolean> usage) {
		this.usage = usage;
	}

	public void retryWith(RetryPolicy retries) {
		this.retries = retries;
	}

	public boolean isOffline() {
		return Objects.nonNull(this.fixtures);
	}

	private final AtomicLong invocations =
			new AtomicLong();

	/**
	 * How many reads this client has issued.
	 *
	 * <p>Counted here because this is the only place a broker command can be issued from, so a new
	 * caller cannot forget to report itself. A brief states the number of calls it took to build, and a
	 * tally each caller kept for itself would drift the moment one moved.
	 */
	public long invocationCount() {
		return this.invocations.get();
	}

	public JsonNode run(String command, Map<String, Object> flags) {
		// Before anything else, and before any process exists.
		this.guard.check(command);

		this.usage.accept(command, isOffline());

		ScCommandLine line = new ScCommandLine(this.executable, command);
		flags.forEach(line::flag);

		// Retried here rather than inside execute(), so a fixture read — which cannot fail
		// transiently — is not needlessly wrapped.
		//
		// The count is taken inside the retry: rate limits are spent by processes, not intents,
		// and counting once under retries hid a third of the calls a bad window actually made.
		if (Objects.nonNull(this.fixtures)) {
			this.invocations.incrementAndGet();
			return readFixture(command, flags);
		}
		return this.retries.execute(() -> {
			this.invocations.incrementAndGet();
			return execute(line);
		});
	}

	public JsonNode run(String command) {
		return run(command, Map.of());
	}

	private JsonNode execute(ScCommandLine line) {
		// Output goes to files, not pipes, as ClaudeBackendService's does: reading the pipe first and timing
		// out afterwards gives a timeout that can never fire, since a wedged `sc` holds stdout open. Files
		// also drain stderr, so an `sc` filling the 64KB buffer cannot deadlock against a missing reader.
		Path out;
		Path err;
		try {
			out = Files.createTempFile("sc-", ".out");
			err = Files.createTempFile("sc-", ".err");
		}
		catch (IOException ex) {
			throw new BrokerException("could not create a temp file for `sc " + line.command() + "`",
					ex);
		}

		try {
			Process process;
			try {
				process = new ProcessBuilder(line.argv())
						.redirectOutput(out.toFile())
						.redirectError(err.toFile())
						.start();
			}
			catch (IOException ex) {
				throw new BrokerException.NotInstalled(this.executable, ex);
			}

			try {
				if (!process.waitFor(this.timeout.toMillis(), TimeUnit.MILLISECONDS)) {
					process.destroyForcibly();
					throw new BrokerException("`sc " + line.command() + "` timed out after "
							+ this.timeout.toSeconds() + "s");
				}
				String stdout = Files.readString(out, StandardCharsets.UTF_8);
				return this.reader.read(line.command(), stdout, process.exitValue());
			}
			catch (IOException ex) {
				throw new BrokerException("`sc " + line.command() + "` could not be read", ex);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new BrokerException("`sc " + line.command() + "` was interrupted", ex);
			}
			finally {
				process.destroy();
			}
		}
		finally {
			try {
				Files.deleteIfExists(out);
				Files.deleteIfExists(err);
			}
			catch (IOException ignored) {
				// Best effort: a leftover temp file is not worth masking the real outcome for.
			}
		}
	}

	private JsonNode readFixture(String command, Map<String, Object> flags) {
		for (String candidate : FixtureNames.candidatesFor(command, flags)) {
			Path path = this.fixtures.resolve(candidate);
			if (Files.isReadable(path)) {
				try {
					return this.reader.read(command, Files.readString(path), 0);
				}
				catch (IOException ex) {
					throw new BrokerException("fixture " + candidate + " could not be read", ex);
				}
			}
		}
		// A missing fixture fails loudly. Returning empty data would let a suite go green while
		// testing nothing, which is the failure this whole offline mode exists to avoid.
		throw new BrokerException("No fixture for `sc " + command + "` in " + this.fixtures
				+ ". Tried: " + String.join(", ", FixtureNames.candidatesFor(command, flags)));
	}
}
