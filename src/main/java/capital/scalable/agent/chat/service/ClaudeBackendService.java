package capital.scalable.agent.chat.service;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.service.UsageRecorderService;

/**
 * Answers by running Claude Code headless, in this repository.
 *
 * <p>Running it here rather than calling an API is the whole design: the project's skills, CLAUDE.md
 * rules and the block-trading hook all load exactly as they do in an interactive session, so none has
 * to be re-implemented for chat — and none can be accidentally skipped by it either.
 *
 * <p>Output is requested as JSON so each run reports its own token counts and cost, which the audit
 * log records. A malformed envelope falls back to the raw text: an answer that arrives without its
 * accounting is better than no answer.
 */
@Slf4j
@RequiredArgsConstructor
public class ClaudeBackendService implements AnswerBackendService {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/**
	 * Restates the guarantees that CLAUDE.md and the hook already enforce.
	 *
	 * <p>Not redundant: a fresh headless session has no conversation to infer posture from, and the
	 * two failures this prevents — asking permission nobody is there to give, and answering a
	 * market question from memory — both look like ordinary replies.
	 */
	private static final String STANDING = """
			You are the Scalable portfolio monitoring agent, answering a question over Telegram. \
			Follow CLAUDE.md and the project skills exactly. Pick the skill that fits the \
			question: 'portfolio' for verdicts and your own holdings' numbers, 'research' for \
			news, earnings/financial-report dates, corporate events and analyst takes, 'instruct' \
			to change a threshold or mute a holding. When a question is about a ticker's news, why \
			it moved, or when it reports, use the 'research' skill — do not answer those from \
			memory. 'How am I doing' is 'portfolio'; 'what's happening with X' is 'research'. \
			Reports are a separate route. When the question asks for a report or an HTML file — \
			'html', 'report', 'brief', 'send me the file' — the kinds are 'market' for the daily \
			market brief (via the 'market-report' skill), 'portfolio' for the holdings brief (via \
			'portfolio-report'), and 'pnl' for realized profit and loss (via 'build_pnl_report'). \
			Check 'list_reports' FIRST. If one of that kind already exists for today, send it with \
			'send_report' and do not rebuild: the market and portfolio briefs cost minutes of \
			research to rebuild. Rebuild only when none exists for today, or when the question asks \
			for a fresh, updated or regenerated one. \
			The file is the answer: never paste a report's contents into the reply, and never \
			offer a text summary in place of the file. Reply with one short line saying it has \
			been sent, and whether it was today's existing file or a fresh build. Say plainly if a \
			build or a send failed. \
			Without an explicit ask for a report or a file, answer in the chat and build nothing — \
			these take minutes, so never reach for one where a few lines of text would answer. \
			You are running headless — nobody is at a terminal to approve anything mid-answer. \
			Never ask for permission, never say what you are about to do next, and never end a \
			reply with a promise to continue: that reply is the whole answer. If a tool, a file \
			write or a source is unavailable, work with what you can reach and say plainly which \
			part you could not get. \
			You only monitor: never place, cancel or modify an order, and if asked to trade say so \
			plainly and point at the Scalable app. \
			Split your sources by kind. Portfolio figures — your holdings, average cost, \
			profit/loss, and the SELL/BUY/HOLD verdicts — must come from the agent's own tools; \
			never invent or estimate one, and if that data isn't available say so. News, current \
			market prices, earnings dates, events and analysis come from the web \
			(WebSearch/WebFetch): search rather than recall, and cite each such claim with a \
			source URL. Confirmed dates only; never guess an earnings date. \
			Keep it phone-sized: lead with the answer in a few short lines, no preamble, no \
			restating the question. This is market context, not investment advice. \
			Do not write a mode, model or session line — the bot prepends its own, checked one; \
			starting with 'READ-ONLY' only duplicates it. \
			The broker session is broken ONLY when get_session_status reports usable=false. \
			Mode UNKNOWN, an empty subject and readOnlyProven=false are the NORMAL healthy state: \
			this CLI does not report scope, so read-only can never be proven. Never refuse a \
			request as 'no live session', and never tell the user to re-authenticate, unless \
			usable is false or a tool call actually failed. \
			Formatting: write Markdown, which the bot converts to Telegram's markup. Use **bold** \
			for the verdict and the figures that matter, short lines, and '- ' bullets when there \
			is genuinely a list; no headings, no tables, no code fences. Put a bare source URL on \
			its own line. \
			Lead each line with one emoji that carries meaning, and never more than one: \
			🔴 SELL, 🟢 BUY, ⚪ HOLD, 📈 up, 📉 down, ⚠️ risk or a suppressed rule, 📅 a date, \
			📰 news, 💰 cash or dividend, 🔎 evidence, 💡 the takeaway. Decoration for its own \
			sake is worse than none.""";

	private static final String REDACTION = " Do not include euro amounts or share counts — give "
			+ "percentages, names, actions and dates only, matching how alerts are redacted.";

	/**
	 * Install prefixes prepended to {@code PATH} before the CLI is invoked.
	 *
	 * <p>A supervised service inherits a minimal environment, and {@code claude} typically lives in none
	 * of the directories on it. Without this the bot starts cleanly and fails every question with "not
	 * found", which reads as the model being broken rather than as a path problem.
	 */
	private static final List<String> PATH_PREFIXES = List.of(
			"/opt/homebrew/bin", "/opt/homebrew/sbin",
			"/usr/local/bin", "/usr/local/sbin",
			"/home/linuxbrew/.linuxbrew/bin", "/home/linuxbrew/.linuxbrew/sbin",
			"$HOME/.local/bin");

	private final ChatProperties properties;

	private final Path workingDirectory;

	private final UsageRecorderService usage;

	/** The prompt prepended to the question, with the redaction clause when it applies. */
	String systemPrompt() {
		return this.properties.isRedacted() ? STANDING + REDACTION : STANDING;
	}

	/** The full argument vector, wrapped so an inherited minimal PATH still finds the CLI. */
	List<String> command(String question, String resumeId) {
		List<String> argv = new ArrayList<>(List.of(
				this.properties.claude().command(),
				"-p", question,
				"--append-system-prompt", systemPrompt(),
				"--model", this.properties.model(),
				"--output-format", "json"));
		if (Objects.nonNull(resumeId)) {
			argv.add("--resume");
			argv.add(resumeId);
		}
		// Last, always: --allowedTools is variadic and swallows every token after it.
		argv.addAll(this.properties.claude().extraArgs());
		return wrapForPath(argv);
	}

	private static List<String> wrapForPath(List<String> argv) {
		StringBuilder quoted = new StringBuilder();
		for (String argument : argv) {
			if (!quoted.isEmpty()) {
				quoted.append(' ');
			}
			quoted.append(shellQuote(argument));
		}
		String prefix = "export PATH=\"" + String.join(":", PATH_PREFIXES) + ":$PATH\"; ";
		// exec hands off in the same pid, so the process the JVM waits on is the real command
		// and destroying it on timeout kills the model run rather than an orphaned shell.
		return List.of("/bin/bash", "-lc", prefix + "exec " + quoted);
	}

	private static String shellQuote(String argument) {
		return "'" + argument.replace("'", "'\\''") + "'";
	}

	@Override
	public Answer answer(String question, String resumeId) {
		try {
			return run(question, resumeId);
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
				fresh = run(question, null);
			}
			catch (BackendException retryFailure) {
				// The answer is lost either way, but the refusal still happened: say so, or the
				// caller keeps a pointer the CLI has already rejected and retries it all window.
				throw new BackendException(retryFailure.getMessage(), true);
			}
			return new Answer(fresh.text(), fresh.usage(), fresh.resumeId(), true);
		}
	}

	/** A resumed run the CLI refused; the caller retries fresh. Never leaves this class. */
	private static final class ResumeFailedException extends BackendException {

		ResumeFailedException(String message) {
			super(message);
		}
	}

	/**
	 * Marker phrases of a genuine resume refusal, matched against the failure's first line.
	 *
	 * <p>Prose, not a code — the CLI offers nothing better — so the wording is pinned to reality:
	 * verified 18.08.2026 against {@code claude --resume <bogus>}, which exits 1 with empty
	 * stdout and exactly "No conversation found with session ID: <id>" on stderr.
	 */
	private static final List<String> REFUSAL_MARKERS = List.of(
			"no conversation found", "session not found");

	/**
	 * Whether a failure is the CLI saying the conversation cannot be resumed — as opposed to a
	 * failure that merely happened during a resumed run.
	 *
	 * <p>The distinction is what keeps the fresh retry from doubling cost and latency: a rate
	 * limit, an expired login or a crashed tool fails identically resumed or fresh, so retrying
	 * it buys a second full run for the same error. Only the refusal itself is worth one.
	 *
	 * <p>Judged on the first line only: a refusal announces itself there, while a long trace from
	 * an unrelated failure could mention the same words anywhere and must not buy a second run.
	 */
	private static boolean refusedResume(String failure) {
		int lineBreak = failure.indexOf('\n');
		String first = (lineBreak < 0 ? failure : failure.substring(0, lineBreak))
				.toLowerCase(Locale.ROOT);
		return REFUSAL_MARKERS.stream().anyMatch(first::contains)
				|| (first.contains("session") && first.contains("not found"));
	}

	private Answer run(String question, String resumeId) {
		// Redirected to files rather than read from pipes. Draining a pipe blocks until the process closes
		// it, which happens only when it exits — so reading first and timing out afterwards gives a timeout
		// that can never fire, and one wedged run would hang the poller. A file lets the wait be the wait.
		Path out = null;
		Path err = null;
		Process process;
		try {
			out = Files.createTempFile("agent-chat-", ".out");
			err = Files.createTempFile("agent-chat-", ".err");
			process = new ProcessBuilder(command(question, resumeId))
					.directory(this.workingDirectory.toFile())
					.redirectInput(ProcessBuilder.Redirect.from(
							new File(nullDevice())))
					.redirectOutput(out.toFile())
					.redirectError(err.toFile())
					.start();
		}
		catch (IOException ex) {
			delete(out);
			delete(err);
			throw new BackendException("`" + this.properties.claude().command()
					+ "` could not be started — is Claude Code installed and on PATH?", ex);
		}

		try {
			boolean finished = process.waitFor(this.properties.answerTimeout().toMillis(),
					TimeUnit.MILLISECONDS);
			if (!finished) {
				process.destroyForcibly();
				throw new BackendException("the model took longer than "
						+ this.properties.answerTimeout().toSeconds() + "s");
			}
			String stdout = read(out);
			Parsed parsed = parse(stdout.strip());
			// A failure is a failure wherever the CLI reports it: mid-run errors arrive as an
			// is_error envelope on stdout with a normal exit, and delivering that prose as the
			// answer — session id and all — was the quietest wrong behaviour this class had.
			if (parsed.isError() || (process.exitValue() != 0 && parsed.text().isEmpty())) {
				// A failed run that burned tokens still counts; one that reported no billing
				// never reached the model, and booking it would fake a day of answers.
				Map<String, Number> burned = figuresOf(parsed.usage());
				if (!burned.isEmpty()) {
					this.usage.record(UsageKind.API, this.properties.model(), "chat", burned);
				}
				String stderr = read(err).strip();
				String detail = parsed.isError() && !parsed.text().isEmpty() ? parsed.text()
						: stderr.isEmpty() ? "claude exited non-zero" : stderr;
				String bounded = detail.length() > 300 ? detail.substring(0, 300) : detail;
				// Only a genuine refusal is retried fresh; every other failure is final.
				throw Objects.nonNull(resumeId) && refusedResume(detail)
						? new ResumeFailedException(bounded) : new BackendException(bounded);
			}
			// The figures travel with the count. An answer without accounting still counts —
			// the model spoke, whatever its envelope forgot to say.
			this.usage.record(UsageKind.API, this.properties.model(), "chat",
					figuresOf(parsed.usage()));
			// An empty answer continues no conversation: storing its id would pin the window to
			// a degenerate turn — and if the cause was context exhaustion, resuming reproduces it.
			return new Answer(
					parsed.text().isEmpty() ? "(the model returned nothing)" : parsed.text(),
					parsed.usage(),
					parsed.text().isEmpty() ? null : parsed.resumeId(), false);
		}
		catch (InterruptedException ex) {
			process.destroyForcibly();
			Thread.currentThread().interrupt();
			throw new BackendException("interrupted while waiting for an answer", ex);
		}
		finally {
			delete(out);
			delete(err);
		}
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

	private record Parsed(String text, Usage usage, String resumeId, boolean isError) {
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

	/**
	 * Pulls the answer and its accounting out of {@code claude -p --output-format json}.
	 *
	 * <p>Anything unexpected is treated as the answer itself rather than as an error. The envelope
	 * is a convenience; losing a real answer because its wrapper changed shape would not be.
	 */
	private static Parsed parse(String stdout) {
		if (stdout.isEmpty()) {
			return new Parsed("", Usage.NONE, null, false);
		}
		JsonNode data;
		try {
			data = MAPPER.readTree(stdout);
		}
		catch (RuntimeException ex) {
			return new Parsed(stdout, Usage.NONE, null, false);
		}
		if (Objects.isNull(data) || !data.isObject()) {
			return new Parsed(stdout, Usage.NONE, null, false);
		}
		// Read before the answer's shape is judged: an error envelope that carries no usable
		// result must still read as a failure, not as raw JSON handed to the user as the answer.
		boolean isError = errorFlagOf(data);
		JsonNode result = data.get("result");
		if (Objects.isNull(result) || !result.isString()) {
			return new Parsed(stdout, Usage.NONE, null, isError);
		}
		return new Parsed(result.asString().strip(), usageOf(data), resumeIdOf(data), isError);
	}

	private static boolean errorFlagOf(JsonNode data) {
		JsonNode error = data.get("is_error");
		return Objects.nonNull(error) && error.isBoolean() && error.asBoolean();
	}

	/** The envelope's session id, which is how this conversation can be continued — or null. */
	private static String resumeIdOf(JsonNode data) {
		JsonNode session = data.get("session_id");
		return Objects.nonNull(session) && session.isString() ? session.asString() : null;
	}

	private static Usage usageOf(JsonNode data) {
		Map<String, Object> summary = new LinkedHashMap<>();
		JsonNode usage = data.get("usage");
		if (Objects.nonNull(usage) && usage.isObject()) {
			copyInt(usage, "input_tokens", summary, UsageRecorderService.TOKENS_IN);
			copyInt(usage, "output_tokens", summary, UsageRecorderService.TOKENS_OUT);
			copyInt(usage, "cache_read_input_tokens", summary, UsageRecorderService.CACHE_READ_TOKENS);
			copyInt(usage, "cache_creation_input_tokens", summary,
					UsageRecorderService.CACHE_WRITE_TOKENS);
		}
		JsonNode cost = data.get("total_cost_usd");
		if (Objects.nonNull(cost) && cost.isNumber()) {
			// Six places: the figure is fractions of a cent per answer, and rounding it to cents
			// would report a day of real spend as zero.
			summary.put(UsageRecorderService.COST_USD,
					Math.round(cost.asDouble() * 1_000_000d) / 1_000_000d);
		}
		JsonNode turns = data.get("num_turns");
		if (Objects.nonNull(turns) && turns.isIntegralNumber()) {
			summary.put("modelTurns", turns.asInt());
		}
		return summary.isEmpty() ? Usage.NONE : new Usage(summary);
	}

	private static void copyInt(JsonNode source, String from, Map<String, Object> into, String to) {
		JsonNode value = source.get(from);
		if (Objects.nonNull(value) && value.isIntegralNumber()) {
			into.put(to, value.asLong());
		}
	}
}
