package capital.scalable.agent.chat.service;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import lombok.extern.slf4j.Slf4j;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.usage.service.UsageRecorderService;

/**
 * Answers by running Antigravity CLI ({@code agy}) headless, in this repository.
 *
 * <p>Everything measured against the 1.1.27 binary is written into this class rather than assumed:
 * the envelope's field names, and that a refused tool arrives as {@code denied_actions} with the
 * run still exiting 0.
 *
 * <p>Also measured: {@code status} says the run finished, not that the answer is whole; no cost
 * is reported; and a dead conversation id is ignored rather than refused.
 *
 * <p>The CLI has no system-prompt flag, so the standing prompt rides in the {@code -p} argument
 * ahead of the question. It loads the playbooks as skills of its own, from the tree its child
 * home is pointed at, so the prompt names no routing table; the MCP tools remain the fallback.
 */
@Slf4j
public class AntigravityBackendService extends CliBackendService {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** How far the CLI's own ceiling sits below the agent's, so its report always lands first. */
	private static final long CLI_TIMEOUT_MARGIN_SECONDS = 5;

	/**
	 * Pointed at a path that does not exist — deliberately unreachable, not merely absent. Set,
	 * the CLI skips the keyring and reads its file token store; unset, it probes
	 * {@code /run/user/<uid>/bus} on its own and blocks 60 s on a locked keyring at boot.
	 */
	public static final Map<String, String> FILE_TOKEN_STORE =
			Map.of("DBUS_SESSION_BUS_ADDRESS", "unix:path=/nonexistent/bus");

	/** The figure this CLI reports and Claude Code does not; the tally now has a slot for it. */
	static final String THINKING_TOKENS = UsageRecorderService.THINKING_TOKENS;

	private final String command;

	private final String modelName;

	private final List<String> extraArgs;

	private final boolean redacted;


	public AntigravityBackendService(String command, String model, List<String> extraArgs,
			boolean redacted, Duration answerTimeout, Path workingDirectory,
			UsageRecorderService usage, ChildEnvironmentService environment) {
		super(model, answerTimeout, workingDirectory, usage, environment);
		this.command = command;
		this.modelName = model;
		this.extraArgs = List.copyOf(extraArgs);
		this.redacted = redacted;
	}

	/** The child's environment for this CLI: the allow-list PATH, and the keyring bypassed. */
	public static ChildEnvironmentService environmentFor(String command, List<String> executables) {
		return new ChildEnvironmentService(command, executables, FILE_TOKEN_STORE);
	}

	/**
	 * As above, with the child's own root as its home — where this CLI reads its MCP
	 * registration, permissions and hooks, none of them shared with the user's session.
	 */
	public static ChildEnvironmentService environmentFor(String command, List<String> executables,
			Path root) {
		return environmentFor(command, executables, root, Map.of());
	}

	/** As above, plus what the child's servers read from the environment — a credential, say. */
	public static ChildEnvironmentService environmentFor(String command, List<String> executables,
			Path root, Map<String, String> extra) {
		Map<String, String> overrides = new LinkedHashMap<>(FILE_TOKEN_STORE);
		overrides.put("HOME", root.toString());
		overrides.putAll(extra);
		return new ChildEnvironmentService(command, executables, overrides);
	}

	/** Resumes by id, reports no cost, and names a refused tool in the envelope. */
	@Override
	public Capabilities capabilities() {
		return new Capabilities(true, false, RefusalSignal.ENVELOPE);
	}

	@Override
	protected String commandName() {
		return this.command;
	}

	/** The instructions the question is prefixed with, since the CLI takes no system prompt. */
	String standingPrompt() {
		return StandingPrompt.forPlaybooks(this.redacted);
	}

	@Override
	protected List<String> command(String question, String resumeId) {
		List<String> argv = new ArrayList<>(List.of(
				this.command,
				"-p", standingPrompt() + "\n\nQuestion: " + question,
				"--output-format", "json",
				"--model", this.modelName,
				// The CLI's own ceiling defaults to 5m; derived from the answer timeout, less a
				// margin, so its report always lands first.
				//
				// Set equal, the two expire together and destroyForcibly() is as likely to win,
				// so the reply carries the agent's generic message rather than the CLI's.
				"--print-timeout", cliTimeoutSeconds() + "s"));
		if (Objects.nonNull(resumeId)) {
			argv.add("--conversation");
			argv.add(resumeId);
		}
		argv.addAll(this.extraArgs);
		return argv;
	}

	/** The CLI's ceiling: the agent's, less a margin, and never below a second. */
	private long cliTimeoutSeconds() {
		return Math.max(1, answerTimeout().minusSeconds(CLI_TIMEOUT_MARGIN_SECONDS).toSeconds());
	}

	/** Never: this CLI does not fail a refused resume, it ignores the flag and answers fresh. */
	@Override
	protected boolean refusedResume(String failure) {
		return false;
	}

	/** The only trace of a lost conversation: the id handed back is not the one asked for. */
	@Override
	protected boolean continuityLost(String requested, Parsed parsed) {
		return Objects.nonNull(requested) && !requested.equals(parsed.resumeId());
	}

	@Override
	protected Parsed parse(String stdout) {
		if (stdout.isEmpty()) {
			return new Parsed("", Usage.NONE, null, false, List.of());
		}
		JsonNode data;
		try {
			data = MAPPER.readTree(stdout);
		}
		catch (RuntimeException ex) {
			return new Parsed(stdout, Usage.NONE, null, false, List.of());
		}
		if (Objects.isNull(data) || !data.isObject()) {
			return new Parsed(stdout, Usage.NONE, null, false, List.of());
		}
		// `status` is read for one thing only: ERROR. SUCCESS and CANCELED were both observed on
		// denied runs, and SUCCESS on clean ones, so neither says anything about the answer.
		boolean isError = "ERROR".equals(text(data, "status"));
		String response = Objects.requireNonNullElse(text(data, "response"), "").strip();
		if (isError) {
			String error = Objects.requireNonNullElse(text(data, "error"), "the CLI reported ERROR");
			return new Parsed(error, usageOf(data), null, true, refusalsOf(data));
		}
		return new Parsed(response, usageOf(data), text(data, "conversation_id"), false,
				refusalsOf(data));
	}

	private static String text(JsonNode data, String field) {
		JsonNode node = data.get(field);
		return Objects.nonNull(node) && node.isString() ? node.asString() : null;
	}

	/**
	 * The tools the CLI refused, from {@code denied_actions} — the only reliable signal.
	 *
	 * <p>What it reports is the permission <em>category</em>, so a bare {@code "mcp"} would
	 * reach the user as "Could not use mcp", which says nothing about what is missing or what
	 * would fix it. The category becomes a phrase, and the concrete tools it names are kept.
	 */
	private static List<String> refusalsOf(JsonNode data) {
		JsonNode denials = data.get("denied_actions");
		if (Objects.isNull(denials) || !denials.isArray()) {
			return List.of();
		}
		if (!denials.isEmpty()) {
			// Whole, because the two fields read below can say no more than "McpTool".
			log.warn("The CLI denied: {}", denials);
		}
		Map<String, List<String>> byAction = new LinkedHashMap<>();
		for (JsonNode denial : denials) {
			String action = text(denial, "action");
			if (Objects.isNull(action)) {
				continue;
			}
			List<String> tools = byAction.computeIfAbsent(action, key -> new ArrayList<>());
			String tool = text(denial, "display_name");
			if (Objects.nonNull(tool) && !tools.contains(tool)) {
				tools.add(tool);
			}
		}
		List<String> refusals = new ArrayList<>();
		byAction.forEach((action, tools) -> refusals.add(tools.isEmpty() ? phrase(action)
				: phrase(action) + " (" + String.join(", ", tools) + ")"));
		return List.copyOf(refusals);
	}

	/** The category as a reader of the reply can act on it. */
	private static String phrase(String action) {
		return switch (action) {
			case "mcp" -> "a tool this provider is not allowed to call";
			case "read_file" -> "a file or directory read";
			case "command" -> "a shell command";
			default -> action;
		};
	}

	/** Tokens only. No cost field exists, and none is invented; the tally shows it unavailable. */
	private static Usage usageOf(JsonNode data) {
		Map<String, Object> summary = new LinkedHashMap<>();
		JsonNode usage = data.get("usage");
		if (Objects.nonNull(usage) && usage.isObject()) {
			copyInt(usage, "input_tokens", summary, UsageRecorderService.TOKENS_IN);
			copyInt(usage, "output_tokens", summary, UsageRecorderService.TOKENS_OUT);
			copyInt(usage, "cache_read_tokens", summary, UsageRecorderService.CACHE_READ_TOKENS);
			copyInt(usage, "thinking_tokens", summary, THINKING_TOKENS);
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
