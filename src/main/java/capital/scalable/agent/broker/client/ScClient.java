package capital.scalable.agent.broker.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
 *
 * <p>One exception to "reads only": the read-only sign-in the user asks for, behind
 * {@link CommandGuard#checkReadOnlySignIn}. Its argv is a constant, so no caller can drop the
 * read-only flag, and the user finishes it in a browser.
 */
// Private as the hand-written one was: construction goes through live() and offline(), which
// decide fixture mode. A public constructor would let a caller skip that decision.
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public class ScClient {

	/** The whole sign-in argv after the executable. A constant: nothing can arrive without the flag. */
	static final List<String> READ_ONLY_SIGN_IN = List.of("login", "--local-read-only");

	/** Lines returned from the sign-in's output: the link and its instructions, never a dump. */
	private static final int SIGN_IN_LINES = 40;

	private static final Duration SIGN_IN_POLL = Duration.ofMillis(250);

	private static final Pattern URL = Pattern.compile("https://\\S+");

	private static final Pattern ANSI = Pattern.compile("\u001B\\[[;\\d]*[A-Za-z]");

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

	/** Told of every read the broker refused for rate, whoever asked, so none can miss the pause. */
	private Runnable rateLimited = () -> { };

	public void onRateLimit(Runnable rateLimited) {
		this.rateLimited = rateLimited;
	}

	public void retryWith(RetryPolicy retries) {
		this.retries = retries;
	}

	/** Configured, never defaulted: a sign-in with no configured windows refuses to start. */
	private Duration signInLinkWait;

	private Duration signInTimeout;

	/** One sign-in at a time: a second request while one waits would only race it. */
	private final AtomicReference<Process> signingIn = new AtomicReference<>();

	public void signInWith(Duration linkWait, Duration timeout) {
		this.signInLinkWait = linkWait;
		this.signInTimeout = timeout;
	}

	/**
	 * What the sign-in printed before its link appeared, or before it exited.
	 *
	 * @param lines the CLI's own lines, colour codes stripped, at most {@value #SIGN_IN_LINES}
	 * @param link the first https URL printed, or null when none appeared in time
	 * @param waiting true while the process waits for the user to finish in the browser
	 * @param exitCode set only when it has already exited
	 */
	public record SignInStart(List<String> lines, String link, boolean waiting, Integer exitCode) {
	}

	/**
	 * How a started sign-in ended.
	 *
	 * @param timedOut true when the user did not finish within the timeout and it was stopped
	 * @param exitCode the CLI's exit code, or null when it was stopped
	 */
	public record SignInEnd(boolean timedOut, Integer exitCode) {
	}

	/** Starts the read-only sign-in with nobody to tell when it ends. */
	public SignInStart startReadOnlySignIn() {
		return startReadOnlySignIn(end -> { });
	}

	/**
	 * Starts the read-only sign-in and returns its link. The user finishes it; this never types
	 * into it, never repeats it, and never runs any other form of sign-in.
	 *
	 * @param onEnd told once, from a background thread, when the sign-in exits or is stopped
	 */
	public SignInStart startReadOnlySignIn(Consumer<SignInEnd> onEnd) {
		this.guard.checkReadOnlySignIn();
		if (isOffline()) {
			throw new BrokerException("No sign-in in a fixture run: there is no CLI to sign in to.");
		}
		if (Objects.isNull(this.signInLinkWait) || Objects.isNull(this.signInTimeout)) {
			throw new BrokerException("The read-only sign-in is not configured: "
					+ "agent.broker.sign-in.link-wait and .timeout are required.");
		}
		Path out;
		Process process;
		// Check and start under one lock: the MCP tool and the bot's /login run on different
		// threads, and two sign-ins racing would each write the session file.
		synchronized (this.signingIn) {
			Process running = this.signingIn.get();
			if (Objects.nonNull(running) && running.isAlive()) {
				throw new BrokerException("A read-only sign-in is already waiting for you. Finish it "
						+ "in the browser, or wait for it to time out.");
			}
			try {
				out = Files.createTempFile("sc-signin-", ".out");
			}
			catch (IOException ex) {
				throw new BrokerException("could not create a temp file for the sign-in", ex);
			}
			List<String> argv = new ArrayList<>();
			argv.add(this.executable);
			argv.addAll(READ_ONLY_SIGN_IN);
			try {
				process = new ProcessBuilder(argv).redirectErrorStream(true)
						.redirectOutput(out.toFile()).start();
			}
			catch (IOException ex) {
				deleteQuietly(out);
				throw new BrokerException.NotInstalled(this.executable, ex);
			}
			this.signingIn.set(process);
		}
		this.usage.accept(String.join(" ", READ_ONLY_SIGN_IN), false);

		// Wait for the link, then give the rest of the wait to the user.
		long deadline = System.nanoTime() + this.signInLinkWait.toNanos();
		String link = null;
		while (System.nanoTime() < deadline) {
			link = firstUrl(printed(out));
			// An interrupted sleep returns at once, so without the last check this would spin.
			if (Objects.nonNull(link) || !process.isAlive()
					|| Thread.currentThread().isInterrupted()) {
				break;
			}
			sleepQuietly(SIGN_IN_POLL);
		}
		List<String> lines = printed(out);
		link = firstUrl(lines);
		boolean waiting = process.isAlive();
		Integer exitCode = waiting ? null : process.exitValue();
		Thread.ofVirtual().name("sc-signin").start(() -> finishSignIn(process, out, onEnd));
		return new SignInStart(lines, link, waiting, exitCode);
	}

	private void finishSignIn(Process process, Path out, Consumer<SignInEnd> onEnd) {
		SignInEnd end = new SignInEnd(true, null);
		try {
			if (!process.waitFor(this.signInTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
				process.destroyForcibly();
				log.warn("Read-only sign-in timed out after {}", this.signInTimeout);
			}
			else {
				end = new SignInEnd(false, process.exitValue());
				log.info("Read-only sign-in exited with {}", process.exitValue());
			}
		}
		catch (InterruptedException ex) {
			process.destroyForcibly();
			Thread.currentThread().interrupt();
		}
		finally {
			this.signingIn.compareAndSet(process, null);
			deleteQuietly(out);
		}
		try {
			onEnd.accept(end);
		}
		catch (RuntimeException ex) {
			// The sign-in itself is over either way; a listener's failure is only logged.
			log.warn("Sign-in listener failed: {}", ex.getMessage());
		}
	}

	private static List<String> printed(Path out) {
		try {
			return Files.readAllLines(out, StandardCharsets.UTF_8).stream()
					.map(line -> ANSI.matcher(line).replaceAll("").strip())
					.filter(line -> !line.isEmpty())
					.limit(SIGN_IN_LINES)
					.toList();
		}
		catch (IOException ex) {
			return List.of();
		}
	}

	private static String firstUrl(List<String> lines) {
		for (String line : lines) {
			Matcher url = URL.matcher(line);
			if (url.find()) {
				return url.group();
			}
		}
		return null;
	}

	private static void sleepQuietly(Duration wait) {
		try {
			Thread.sleep(wait);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private static void deleteQuietly(Path file) {
		try {
			Files.deleteIfExists(file);
		}
		catch (IOException ignored) {
			// A leftover temp file holds only the link the user was already shown.
		}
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

	/** Per thread, because a call is issued on the thread that asked for it, retries included. */
	private final ThreadLocal<long[]> invocationsHere = ThreadLocal.withInitial(() -> new long[1]);

	/**
	 * How many reads the calling thread has issued.
	 *
	 * <p>What a report states about its own cost. The total above also holds the monitor's cycle
	 * when it runs in the same minute, which printed calls on a report that made none.
	 */
	public long invocationCountOnThisThread() {
		return this.invocationsHere.get()[0];
	}

	private void counted() {
		this.invocations.incrementAndGet();
		this.invocationsHere.get()[0]++;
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
			counted();
			return readFixture(command, flags);
		}
		try {
			return this.retries.execute(() -> {
				counted();
				return execute(line);
			});
		}
		catch (BrokerException.RateLimited ex) {
			this.rateLimited.run();
			throw ex;
		}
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
