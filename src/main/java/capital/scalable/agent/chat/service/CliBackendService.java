package capital.scalable.agent.chat.service;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.service.UsageRecorderService;

/**
 * The part of answering through a CLI that does not depend on which CLI: launch it in the child's
 * environment, wait, time out, read what it wrote, account for it, and retry a refused resume
 * exactly once.
 *
 * <p>A backend supplies the argument vector, the envelope parser and its own refusal idiom, and
 * nothing else.
 *
 * <p>Output goes to files, not pipes. Draining a pipe blocks until the process closes it, which
 * happens only when it exits — so reading first and timing out afterwards gives a timeout that
 * can never fire, and one wedged run would hang the poller. A file lets the wait be the wait.
 */
@Slf4j
public abstract class CliBackendService implements AnswerBackendService {

	private final String model;

	private final Duration answerTimeout;

	private final Path workingDirectory;

	private final UsageRecorderService usage;

	/** The PATH and environment the child gets — an allow-list of executables, never the server's. */
	private final ChildEnvironmentService environment;

	protected CliBackendService(String model, Duration answerTimeout, Path workingDirectory,
			UsageRecorderService usage, ChildEnvironmentService environment) {
		this.model = model;
		this.answerTimeout = answerTimeout;
		this.workingDirectory = workingDirectory;
		this.usage = usage;
		this.environment = environment;
	}

	/**
	 * One run's output, as the backend read it.
	 *
	 * @param refusals the tools the CLI refused the model, by name
	 */
	protected record Parsed(String text, Usage usage, String resumeId, boolean isError,
			List<String> refusals) {
	}

	/**
	 * The full argument vector, exactly as the CLI receives it. Element 0 is the configured
	 * command; {@link #run} swaps in the child's own link to it before launching.
	 */
	protected abstract List<String> command(String question, String resumeId);

	/**
	 * What the CLI reads on stdin, or empty for nothing. A CLI that takes the question as a
	 * positional argument parses one starting with a dash as its own option, or a bare word as a
	 * subcommand; one that reads it from stdin never parses it at all.
	 */
	protected Optional<String> stdin(String question) {
		return Optional.empty();
	}

	/** The envelope on stdout, or the raw text as the answer when it is not one. */
	protected abstract Parsed parse(String stdout);

	/**
	 * Whether a failure is the CLI saying the conversation cannot be resumed — as opposed to a
	 * failure that merely happened during a resumed run. Only the former is worth a second run.
	 */
	protected abstract boolean refusedResume(String failure);

	/** The command as configured, for messages. */
	protected abstract String commandName();

	/**
	 * Whether a run that was asked to resume {@code requested} silently did not — a CLI that
	 * ignores a dead conversation id and answers fresh, exit 0, reports the loss nowhere but in
	 * the id it hands back. The default is the failing kind of CLI, which reports it as an error.
	 */
	protected boolean continuityLost(String requested, Parsed parsed) {
		return false;
	}

	/** The model name every recorded figure is filed under. */
	protected final String model() {
		return this.model;
	}

	/** The answer ceiling, for a backend whose CLI applies its own and must be told this one. */
	protected final Duration answerTimeout() {
		return this.answerTimeout;
	}

	@Override
	public Answer answer(String question, String resumeId) {
		return answer(question, resumeId, Overrides.NONE);
	}

	@Override
	public Answer answer(String question, String resumeId, Overrides overrides) {
		Overrides given = Objects.requireNonNullElse(overrides, Overrides.NONE);
		try {
			return run(question, resumeId, given);
		}
		catch (ResumeFailedException ex) {
			// The conversation is gone — pruned store, upgraded CLI, a foreign id. The user asked
			// a question, not about plumbing: answer it fresh and let the log carry the failure.
			//
			// Marked degraded, so the audit record can say continuity was lost where the reply
			// deliberately does not.
			log.warn("Resuming session failed ({}); answering fresh.", ex.getMessage());
			Answer fresh;
			try {
				fresh = run(question, null, given);
			}
			catch (BackendException retryFailure) {
				// The answer is lost either way, but the refusal still happened: say so, or the
				// caller keeps a pointer the CLI has already rejected and retries it all window.
				//
				// The names travel too: carrying them on the throw in run() and dropping them
				// here left the one path where a refusal explains the failure telling nobody.
				throw new BackendException(retryFailure.getMessage(), true,
						retryFailure.refusals());
			}
			return new Answer(fresh.text(), fresh.usage(), fresh.resumeId(), true, fresh.refusals());
		}
	}

	/** A resumed run the CLI refused; the caller retries fresh. Never leaves this class. */
	private static final class ResumeFailedException extends BackendException {

		ResumeFailedException(String message) {
			super(message);
		}
	}

	/**
	 * The variable naming the file the agent's own hooks append a denial to.
	 *
	 * <p>A hook that hard-blocks a tool leaves the CLI's envelope clean — exit 0, no denial
	 * field — so the hook itself writes the record, one tool name per line, and the run reads it
	 * back. Prevention never needed the envelope; detection does.
	 */
	public static final String DENIAL_LOG = "AGENT_DENIAL_LOG";

	/** Effort values a caller may set; the CLIs take more, but these are the ones both share. */
	private static final Set<String> EFFORTS = Set.of("low", "medium", "high", "xhigh");

	/**
	 * The argv with its {@code --effort} value replaced in place, so it keeps its position ahead
	 * of a variadic {@code --allowedTools}; inserted before that flag where none is configured.
	 */
	static List<String> withEffort(List<String> argv, String effort) {
		if (Objects.isNull(effort) || effort.isBlank()) {
			return argv;
		}
		if (!EFFORTS.contains(effort)) {
			throw new BackendException("unknown reasoning effort \"" + effort + "\"");
		}
		List<String> changed = new ArrayList<>(argv);
		int flag = changed.indexOf("--effort");
		if (flag >= 0 && flag + 1 < changed.size()) {
			changed.set(flag + 1, effort);
			return changed;
		}
		int tools = changed.indexOf("--allowedTools");
		int at = tools >= 0 ? tools : changed.size();
		changed.add(at, effort);
		changed.add(at, "--effort");
		return changed;
	}

	/** A model name as the CLIs spell them, {@code [1m]} suffix included; never a flag or two tokens. */
	private static final Pattern MODEL = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:-]*(\\[[A-Za-z0-9]+])?$");

	/** The argv with its {@code --model} value replaced; every CLI here names one. */
	static List<String> withModel(List<String> argv, String model) {
		if (Objects.isNull(model) || model.isBlank()) {
			return argv;
		}
		if (!MODEL.matcher(model).matches()) {
			throw new BackendException("not a model name: \"" + model + "\"");
		}
		int flag = argv.indexOf("--model");
		if (flag < 0 || flag + 1 >= argv.size()) {
			throw new BackendException("the command names no --model to replace");
		}
		List<String> changed = new ArrayList<>(argv);
		changed.set(flag + 1, model);
		return changed;
	}

	private Answer run(String question, String resumeId, Overrides overrides) {
		// Booked under the model that ran, not the chat model, when a caller replaced it.
		String ran = Objects.isNull(overrides.model()) || overrides.model().isBlank() ? this.model
				: overrides.model();
		// Only the scheduled briefs run on a model and effort of their own.
		String feature = overrides.isEmpty() ? "chat" : "research";
		Path out = null;
		Path err = null;
		Path in = null;
		Path denials = null;
		Process process;
		try {
			out = Files.createTempFile("agent-chat-", ".out");
			err = Files.createTempFile("agent-chat-", ".err");
			denials = Files.createTempFile("agent-chat-", ".denied");
			// Launched directly, so the process the JVM waits on is the CLI itself and destroying
			// it on timeout kills the model run rather than an orphaned shell.
			List<String> argv = withModel(withEffort(command(question, resumeId), overrides.effort()),
					overrides.model());
			argv.set(0, this.environment.executable().toString());
			Optional<String> input = stdin(question);
			if (input.isPresent()) {
				in = Files.createTempFile("agent-chat-", ".in");
				Files.writeString(in, input.get());
			}
			ProcessBuilder builder = new ProcessBuilder(argv);
			builder.environment().clear();
			builder.environment().putAll(this.environment.environment());
			builder.environment().put(DENIAL_LOG, denials.toString());
			process = builder
					.directory(this.workingDirectory.toFile())
					.redirectInput(ProcessBuilder.Redirect.from(Objects.isNull(in) ? new File(nullDevice())
							: in.toFile()))
					.redirectOutput(out.toFile())
					.redirectError(err.toFile())
					.start();
		}
		catch (IOException | IllegalStateException ex) {
			// IOException: the launch itself failed. IllegalStateException: the child's
			// environment could not be built, and its message names the executable at fault.
			delete(out);
			delete(err);
			delete(in);
			delete(denials);
			throw new BackendException("`" + commandName() + "` could not be started — "
					+ ex.getMessage(), ex);
		}

		try {
			boolean finished = process.waitFor(this.answerTimeout.toMillis(), TimeUnit.MILLISECONDS);
			if (!finished) {
				process.destroyForcibly();
				// No envelope to read figures from; the call still happened and may have cost.
				this.usage.record(UsageKind.API, ran, feature);
				throw new BackendException("the model took longer than "
						+ this.answerTimeout.toSeconds() + "s");
			}
			String stdout = read(out);
			Parsed parsed = parse(stdout.strip());
			// A failure is a failure wherever the CLI reports it: mid-run errors arrive as an
			// error envelope on stdout with a normal exit, and delivering that prose as the
			// answer — session id and all — was the quietest wrong behaviour this class had.
			if (parsed.isError() || (process.exitValue() != 0 && parsed.text().isEmpty())) {
				// A failed run that burned tokens still counts; one that reported no billing
				// never reached the model, and booking it would fake a day of answers.
				Map<String, Number> burned = figuresOf(parsed.usage());
				if (burned.values().stream().anyMatch(figure -> figure.doubleValue() > 0)) {
					this.usage.record(UsageKind.API, ran, feature, burned);
				}
				String stderr = read(err).strip();
				String detail = parsed.isError() && !parsed.text().isEmpty() ? parsed.text()
						: stderr.isEmpty() ? commandName() + " exited non-zero" : stderr;
				String bounded = detail.length() > 300 ? detail.substring(0, 300) : detail;
				// Only a genuine refusal is retried fresh; every other failure is final.
				// The refusals travel with the failure: a run that refused a tool AND failed is
				// where knowing which tool matters most, and it was the one path that dropped it.
				List<String> refused = withHookDenials(parsed.refusals(), denials);
				throw Objects.nonNull(resumeId) && refusedResume(detail)
						? new ResumeFailedException(bounded)
						: new BackendException(bounded, false, refused);
			}
			// The figures travel with the count. An answer without accounting still counts —
			// the model spoke, whatever its envelope forgot to say.
			this.usage.record(UsageKind.API, ran, feature, figuresOf(parsed.usage()));
			// Read on the success path too. A CLI that refuses a tool and still exits 0 says so
			// here or in the envelope; a clean run that wrote to stderr is worth a line in the log.
			String stderr = read(err).strip();
			if (!stderr.isEmpty()) {
				log.warn("The CLI wrote to stderr on a successful run: {}",
						stderr.length() > 300 ? stderr.substring(0, 300) : stderr);
			}
			// An empty answer continues no conversation: storing its id would pin the window to
			// a degenerate turn — and if the cause was context exhaustion, resuming reproduces it.
			return new Answer(
					parsed.text().isEmpty() ? "(the model returned nothing)" : parsed.text(),
					parsed.usage(),
					parsed.text().isEmpty() ? null : parsed.resumeId(),
					continuityLost(resumeId, parsed), withHookDenials(parsed.refusals(), denials));
		}
		catch (InterruptedException ex) {
			process.destroyForcibly();
			Thread.currentThread().interrupt();
			throw new BackendException("interrupted while waiting for an answer", ex);
		}
		finally {
			delete(out);
			delete(err);
			delete(in);
			delete(denials);
		}
	}

	/** The envelope's refusals plus whatever the agent's own hooks wrote, deduplicated in order. */
	private static List<String> withHookDenials(List<String> envelope, Path denials) {
		List<String> all = new ArrayList<>(envelope);
		for (String line : read(denials).lines().map(String::strip).toList()) {
			if (!line.isEmpty() && !all.contains(line)) {
				all.add(line);
			}
		}
		return List.copyOf(all);
	}

	/**
	 * The summable part of what an answer cost.
	 *
	 * <p>{@code modelTurns} is deliberately left behind: it belongs to one answer and means nothing
	 * added across a day, unlike tokens and dollars.
	 */
	private static Map<String, Number> figuresOf(Usage usage) {
		Map<String, Number> figures = new LinkedHashMap<>();
		UsageRecorderService.FIGURES.forEach(name -> {
			if (usage.fields().get(name) instanceof Number number) {
				figures.put(name, number);
			}
		});
		return figures;
	}

	/** The server runs on macOS and Linux only, so the POSIX name is the only one needed. */
	private static String nullDevice() {
		return "/dev/null";
	}

	private static String read(Path path) {
		try {
			return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			return "";
		}
	}

	private static void delete(Path path) {
		if (Objects.nonNull(path)) {
			try {
				Files.deleteIfExists(path);
			}
			catch (IOException ex) {
				// A leftover temp file is not worth failing an answered question over.
			}
		}
	}
}
