package capital.scalable.agent.chat.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.config.ChatProperties;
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
public class ClaudeBackendService extends CliBackendService {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final ChatProperties.ProviderProperties provider;

	private final boolean redacted;

	/** The child's MCP registration files, or empty to leave the CLI to its own registrations. */
	private final List<Path> mcpConfigs;

	/**
	 * @param provider this CLI's own settings — command, model, tool arguments
	 * @param bridge the bridge-wide settings every provider shares: redaction, the answer timeout
	 * @param mcpConfigs the files the child's MCP servers come from, in {@code .mcp.json}'s shape;
	 *     with them the CLI is run strict, reaching no server registered anywhere else
	 */
	public ClaudeBackendService(ChatProperties.ProviderProperties provider, ChatProperties bridge,
			Path workingDirectory, UsageRecorderService usage, ChildEnvironmentService environment,
			List<Path> mcpConfigs) {
		super(provider.model(), bridge.answerTimeout(), workingDirectory, usage, environment);
		this.provider = provider;
		this.redacted = bridge.isRedacted();
		this.mcpConfigs = List.copyOf(mcpConfigs);
	}

	/** As above, leaving the CLI its own registrations — the tests' shape, never production's. */
	public ClaudeBackendService(ChatProperties.ProviderProperties provider, ChatProperties bridge,
			Path workingDirectory, UsageRecorderService usage, ChildEnvironmentService environment) {
		this(provider, bridge, workingDirectory, usage, environment, List.of());
	}

	/** The bridge's default provider with its own environment, for a caller that configured one. */
	public ClaudeBackendService(ChatProperties bridge, Path workingDirectory,
			UsageRecorderService usage) {
		this(bridge.defaultProviderSettings(), bridge, workingDirectory, usage,
				new ChildEnvironmentService(bridge.defaultProviderSettings().command(),
						bridge.defaultProviderSettings().executables()));
	}

	/** The bridge's default provider in the environment given. */
	public ClaudeBackendService(ChatProperties bridge, Path workingDirectory,
			UsageRecorderService usage, ChildEnvironmentService environment) {
		this(bridge.defaultProviderSettings(), bridge, workingDirectory, usage, environment);
	}

	/** Resumes by id, prices every run, and names a refused tool in the envelope. */
	@Override
	public Capabilities capabilities() {
		return new Capabilities(true, true, RefusalSignal.ENVELOPE);
	}

	@Override
	protected String commandName() {
		return this.provider.command();
	}

	/** The prompt prepended to the question, with the redaction clause when it applies. */
	String systemPrompt() {
		return StandingPrompt.forSkills(this.redacted);
	}

	/**
	 * The full argument vector, exactly as the CLI receives it.
	 *
	 * <p>No shell in between, and no question in it: {@code -p} is a switch and the prompt a
	 * positional argument, so a question starting with a dash would be parsed as an option and a
	 * bare word as a subcommand. It goes on stdin instead, which the CLI never parses.
	 *
	 * <p>The first element is the configured command; the launch swaps in the child's own link.
	 */
	@Override
	protected List<String> command(String question, String resumeId) {
		List<String> argv = new ArrayList<>(List.of(
				this.provider.command(),
				"-p",
				"--append-system-prompt", systemPrompt(),
				"--model", this.provider.model(),
				"--output-format", "json"));
		if (Objects.nonNull(resumeId)) {
			argv.add("--resume");
			argv.add(resumeId);
		}
		if (!this.mcpConfigs.isEmpty()) {
			argv.add("--mcp-config");
			this.mcpConfigs.forEach(file -> argv.add(file.toAbsolutePath().toString()));
			argv.add("--strict-mcp-config");
		}
		// Last, always: --allowedTools is variadic and swallows every token after it.
		argv.addAll(this.provider.extraArgs());
		return argv;
	}

	@Override
	protected Optional<String> stdin(String question) {
		return Optional.of(question);
	}

	/**
	 * Marker phrases of a genuine resume refusal, matched against the failure's first line.
	 *
	 * <p>Prose, not a code — the CLI offers nothing better — so the wording is pinned to what
	 * {@code claude --resume <bogus>} does: exit 1 with empty stdout and exactly
	 * "No conversation found with session ID: <id>" on stderr.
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
	@Override
	protected boolean refusedResume(String failure) {
		int lineBreak = failure.indexOf('\n');
		String first = (lineBreak < 0 ? failure : failure.substring(0, lineBreak))
				.toLowerCase(Locale.ROOT);
		return REFUSAL_MARKERS.stream().anyMatch(first::contains)
				|| (first.contains("session") && first.contains("not found"));
	}

	/**
	 * Pulls the answer and its accounting out of {@code claude -p --output-format json}.
	 *
	 * <p>Anything unexpected is treated as the answer itself rather than as an error. The envelope
	 * is a convenience; losing a real answer because its wrapper changed shape would not be.
	 */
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
		// Read before the answer's shape is judged: an error envelope that carries no usable
		// result must still read as a failure, not as raw JSON handed to the user as the answer.
		boolean isError = errorFlagOf(data);
		JsonNode result = data.get("result");
		if (Objects.isNull(result) || !result.isString()) {
			return new Parsed(isError ? errorOf(data, stdout) : stdout, usageOf(data), null, isError,
					refusalsOf(data));
		}
		return new Parsed(result.asString().strip(), usageOf(data), resumeIdOf(data), isError,
				refusalsOf(data));
	}

	/** What a run that ended without a result says went wrong: its errors, else how it ended. */
	private static String errorOf(JsonNode data, String stdout) {
		List<String> said = new ArrayList<>();
		data.path("errors").forEach(error -> {
			if (error.isString()) {
				said.add(error.asString());
			}
		});
		if (!said.isEmpty()) {
			return String.join("; ", said);
		}
		JsonNode subtype = data.path("subtype");
		return subtype.isString() ? "the run ended with " + subtype.asString() : stdout;
	}

	/**
	 * The tools the CLI refused the model, from {@code permission_denials}.
	 *
	 * <p>A refused tool ends the run with {@code is_error} false and exit 0 — the answer looks
	 * complete and is not. This field is the only structured trace; the model's own candour
	 * about it is not relied on.
	 */
	private static List<String> refusalsOf(JsonNode data) {
		JsonNode denials = data.get("permission_denials");
		if (Objects.isNull(denials) || !denials.isArray()) {
			return List.of();
		}
		List<String> names = new ArrayList<>();
		for (JsonNode denial : denials) {
			JsonNode name = denial.get("tool_name");
			if (Objects.nonNull(name) && name.isString() && !names.contains(name.asString())) {
				names.add(name.asString());
			}
		}
		return List.copyOf(names);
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
