package capital.scalable.agent.chat.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A home directory of the chat child's own, for a CLI that reads its configuration from the
 * user's home rather than from flags: its MCP registration, its permissions, its hooks, and a
 * reference to the user's sign-in — nothing the user's own session shares or can disturb.
 *
 * <p>Built for {@code agy}, whose permission and MCP files are user-global and would otherwise
 * be shared with the user's interactive session. The root is pure
 * configuration: the sign-in is a link to the user's file token store, never a copy.
 */
public class ChildRootService {

	/** Where the CLI keeps the token it wrote when signed in with the keyring unreachable. */
	static final String TOKEN_FILE = ".gemini/antigravity-cli/antigravity-oauth-token";

	private static final String SETTINGS = ".gemini/antigravity-cli/settings.json";

	private static final String MCP_CONFIG = ".gemini/config/mcp_config.json";

	private static final String HOOKS = ".gemini/config/hooks.json";

	private static final String HOOK_SCRIPT = ".gemini/config/block-trading-agy.py";

	private static final String HOOK_RESOURCE = "/agy/block-trading-agy.py";

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/**
	 * Where this CLI loads skills from, and it is the same shape Claude Code uses:
	 * {@code <name>/SKILL.md} with the frontmatter already on the playbooks.
	 *
	 * <p>The config root rather than the workspace one this CLI also documents. The workspace
	 * copy of its hooks file did not load headless, and the child's workspace is deliberately
	 * empty, so pointing there would mean handing it the repository back.
	 */
	private static final String SKILLS = ".gemini/config/skills";

	/**
	 * An empty directory the child runs in, instead of this repository.
	 *
	 * <p>This CLI reads no skills and no AGENTS.md from a working directory — it is served
	 * everything through MCP — so pointing it at the repository offers it nothing.
	 *
	 * <p>It invites trouble instead: asked a real question, its first act was to list the
	 * directory. That was refused, and the refusal ended the turn with no answer at all.
	 */
	private static final String WORKSPACE = "workspace";

	private final Path userHome;

	private final Path sharedHook;

	/**
	 * The tree of {@code <name>/SKILL.md} links this CLI is pointed at, kept in the repository
	 * beside Claude Code's own so both providers' wiring is visible and reviewed rather than
	 * conjured at startup. Every entry in it links to the one playbook file.
	 */
	private final Path skills;

	private final McpRegistrationService registration;

	/** This CLI's own registration file, checked in beside the ones Claude Code reads. */
	private final Path nativeFile;

	private final List<String> allowRules;

	/** Named at construction, so the child's environment can point at it before it is built. */
	private final Path root;

	private boolean prepared;

	private boolean rootCreated;

	/**
	 * @param userHome the home the user signed in from, holding the file token store
	 * @param sharedHook the repository's own block-trading hook, whose matching the child's
	 *     hook imports — one regex, two CLIs
	 * @param skills the repository's tree of skill links, pointed at from the child's home
	 * @param registration reads the file below and fills its placeholders
	 * @param nativeFile this CLI's own registration, in its own shape
	 * @param allowRules the CLI's own permission rules for what the child may call
	 */
	public ChildRootService(Path userHome, Path sharedHook, Path skills,
			McpRegistrationService registration, Path nativeFile, List<String> allowRules) {
		this.userHome = userHome;
		this.sharedHook = sharedHook;
		this.skills = skills;
		this.registration = registration;
		this.nativeFile = nativeFile;
		this.allowRules = List.copyOf(allowRules);
		// Named, not created, and nothing is validated here. This runs while the provider beans
		// are built, where a throw closes the whole context and takes the monitor, the digest
		// and the MCP server with it — the failure the runner is arranged to prevent.
		this.root = Path.of(System.getProperty("java.io.tmpdir"))
				.resolve("agent-chat-root-" + UUID.randomUUID());
	}

	/** The empty directory the child runs in; nothing of this repository is reachable from it. */
	public Path workspace() {
		return this.root.resolve(WORKSPACE);
	}

	/** Where the root is, built or not. */
	public Path root() {
		return this.root;
	}

	/** The host clears old files under its temp directory, the hook among them, while this runs. */
	private boolean isIntact() {
		return Files.isDirectory(workspace()) && Files.isSymbolicLink(this.root.resolve(TOKEN_FILE))
				&& Stream.of(SETTINGS, MCP_CONFIG, HOOK_SCRIPT, HOOKS)
						.allMatch(file -> Files.isRegularFile(this.root.resolve(file)))
				&& (!Files.isDirectory(this.skills) || Files.isDirectory(this.root.resolve(SKILLS)));
	}

	/**
	 * Builds the root once, and again if part of it has gone.
	 *
	 * @throws IllegalStateException naming what is missing — above all the sign-in file, which
	 *     only the user can create: the provider is unavailable until they do
	 */
	public synchronized Path prepare() {
		if (this.prepared && isIntact()) {
			return this.root;
		}
		this.prepared = false;
		// The port imports its matching from this file by absolute path, and a path that
		// resolves nowhere leaves the child with a hook that denies everything. Checked here
		// rather than at construction, so a broken checkout costs this provider and no more.
		if (!Files.isRegularFile(this.sharedHook)) {
			throw new IllegalStateException("the block-trading hook is missing: "
					+ this.sharedHook.toAbsolutePath() + ". The antigravity child imports its "
					+ "matching from that file, so the provider is unavailable without it");
		}
		Path signIn = this.userHome.resolve(TOKEN_FILE);
		if (!Files.isRegularFile(signIn)) {
			throw new IllegalStateException("the antigravity provider has no sign-in to use: "
					+ signIn + " does not exist. Sign in once with the keyring unreachable so the "
					+ "token is written to that file; until then the provider is unavailable");
		}
		try {
			Path directory = createRoot();
			Files.createDirectories(workspace());
			write(directory.resolve(SETTINGS), settings());
			write(directory.resolve(MCP_CONFIG), mcpConfig());
			Path script = directory.resolve(HOOK_SCRIPT);
			write(script, hookScript());
			if (!script.toFile().setExecutable(true)) {
				throw new IllegalStateException("could not mark the hook executable: " + script);
			}
			write(directory.resolve(HOOKS), hooks(script));
			Path link = directory.resolve(TOKEN_FILE);
			Files.createDirectories(link.getParent());
			// Deleted first: prepare() is retried after a failure, and a link left by the run
			// that failed would make every retry die with FileAlreadyExistsException.
			Files.deleteIfExists(link);
			Files.createSymbolicLink(link, signIn.toAbsolutePath());
			linkSkills(directory);
			this.prepared = true;
			return directory;
		}
		catch (IOException ex) {
			throw new IllegalStateException("the chat child's root could not be built: "
					+ ex.getMessage(), ex);
		}
	}

	/**
	 * The child's own permissions, and the execution policy that actually honours them.
	 *
	 * <p>The four policies are {@code always-proceed}, {@code request-review} (the default),
	 * {@code strict} and {@code proceed-in-sandbox}, read from the 1.1.27 binary.
	 *
	 * <p>Not {@code strict}, despite the name: it denies every tool needing confirmation and never
	 * consults {@code permissions.allow} at all — even {@code mcp(*)} is refused, so the CLI
	 * answers while reaching nothing.
	 *
	 * <p>Under {@code request-review} the allow-list decides, which is the property wanted:
	 * a granted tool runs, and one that is not granted is refused and named in the reply.
	 *
	 * <p>Built rather than spliced: a rule carrying a quote produces malformed JSON, which this
	 * CLI answers by falling back to its own defaults — every MCP call refused, and nothing
	 * anywhere naming a configuration error.
	 */
	private String settings() {
		ObjectNode settings = MAPPER.createObjectNode();
		settings.put("enableTelemetry", false);
		settings.put("toolPermission", "request-review");
		ArrayNode allow = MAPPER.createArrayNode();
		this.allowRules.forEach(allow::add);
		settings.set("permissions", MAPPER.createObjectNode().set("allow", allow));
		return settings + "\n";
	}

	private String mcpConfig() {
		return this.registration.nativeRegistration(this.nativeFile);
	}

	/**
	 * PreToolUse on the shell tool only; the matcher is a regex over the internal tool name.
	 *
	 * <p>As {@link #settings()}: a path with a quote or a backslash in it must not break the file.
	 */
	private static String hooks(Path script) {
		ObjectNode hook = MAPPER.createObjectNode();
		hook.put("type", "command");
		hook.put("command", script.toString());
		hook.put("timeout", 10);
		ObjectNode matcher = MAPPER.createObjectNode();
		matcher.put("matcher", "run_command");
		matcher.set("hooks", MAPPER.createArrayNode().add(hook));
		ObjectNode event = MAPPER.createObjectNode();
		event.set("PreToolUse", MAPPER.createArrayNode().add(matcher));
		return MAPPER.createObjectNode().set("block-trading", event) + "\n";
	}

	/**
	 * The root itself, owner-only and removed at exit.
	 *
	 * <p>Once, however often prepare() is retried: deleteOnExit() is a no-op on a directory with
	 * children, and this one ends up holding the expanded bearer token and a symlink to the
	 * user's sign-in, so the shutdown hook removes the tree itself.
	 */
	private Path createRoot() throws IOException {
		if (!Files.isDirectory(this.root)) {
			// Owner-only before anything is written: the registration inside carries the token.
			Files.createDirectories(this.root);
			if (this.root.getFileSystem().supportedFileAttributeViews().contains("posix")) {
				Files.setPosixFilePermissions(this.root,
						PosixFilePermissions.fromString("rwx------"));
			}
		}
		if (!this.rootCreated) {
			deleteOnShutdown(this.root);
			this.rootCreated = true;
		}
		return this.root;
	}

	/** Removes a tree when the JVM exits normally; a killed JVM still leaves it behind. */
	static void deleteOnShutdown(Path tree) {
		Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteTree(tree), "chat-root-clean"));
	}

	private static void deleteTree(Path tree) {
		try (var walk = Files.walk(tree)) {
			walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
				try {
					Files.deleteIfExists(path);
				}
				catch (IOException ex) {
					// A leftover file is not worth failing a shutdown over.
				}
			});
		}
		catch (IOException ex) {
			// Same: the tree is in the system temp directory and the OS clears it eventually.
		}
	}

	private String hookScript() throws IOException {
		try (InputStream resource = ChildRootService.class.getResourceAsStream(HOOK_RESOURCE)) {
			if (Objects.isNull(resource)) {
				throw new IllegalStateException("hook resource missing from the jar: " + HOOK_RESOURCE);
			}
			return new String(resource.readAllBytes(), StandardCharsets.UTF_8)
					.replace("__SOURCE__", this.sharedHook.toAbsolutePath().toString());
		}
	}

	/**
	 * Gives the child the playbooks as skills, and nothing else from the repository's tree.
	 *
	 * <p>One link per playbook skill, each to the repository's own link, so an edit to a playbook
	 * is live for both CLIs at once and there is no copy to go stale.
	 *
	 * <p>Only a skill whose file links into {@code playbooks/} is passed on: the tree also holds
	 * the OpenSpec CLI's development skills, which are for a Claude Code session, never for chat.
	 *
	 * <p>An absent tree is not an error: the MCP tools still serve the playbooks.
	 */
	private void linkSkills(Path root) throws IOException {
		if (!Files.isDirectory(this.skills)) {
			return;
		}
		Path dir = root.resolve(SKILLS);
		if (Files.isSymbolicLink(dir)) {
			Files.delete(dir);
		}
		Files.createDirectories(dir);
		try (Stream<Path> entries = Files.list(this.skills)) {
			for (Path entry : entries.toList()) {
				if (!isPlaybook(entry)) {
					continue;
				}
				Path link = dir.resolve(entry.getFileName().toString());
				Files.deleteIfExists(link);
				Files.createSymbolicLink(link, entry.toAbsolutePath());
			}
		}
	}

	/** Whether a skill is one of the playbooks: its SKILL.md links to a file in playbooks/. */
	private static boolean isPlaybook(Path skill) {
		Path file = skill.resolve("SKILL.md");
		try {
			if (!Files.isSymbolicLink(file)) {
				return false;
			}
			Path target = file.toRealPath();
			return Objects.nonNull(target.getParent())
					&& "playbooks".equals(target.getParent().getFileName().toString());
		}
		catch (IOException ex) {
			return false;
		}
	}

	private static void write(Path file, String content) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}
}
