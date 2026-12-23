package capital.scalable.agent.chat.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The child's root holds exactly what the CLI reads from a home — and the hook it carries refuses
 * a trade the same way the repository's own hook does, because it is that hook's logic.
 */
class ChildRootServiceTest {

	private static final Path AGY = Path.of("mcp/chat/antigravity.json");

	private static final Path SHARED_HOOK = Path.of("hooks", "block-trading.py");

	private static final Path SKILLS = Path.of(".agents", "skills");

	@TempDir
	Path userHome;

	/** The repository's own registrations, the token expanded as the server would. */
	private static McpRegistrationService registration(String databaseUri) {
		return new McpRegistrationService(databaseUri,
				Map.of("AGENT_TOKEN", "0123456789abcdef0123456789abcdef"));
	}

	private ChildRootService signedIn(List<String> rules) throws IOException {
		Path token = this.userHome.resolve(ChildRootService.TOKEN_FILE);
		Files.createDirectories(token.getParent());
		Files.writeString(token, "not-a-real-token");
		return new ChildRootService(this.userHome, SHARED_HOOK, SKILLS, registration(""), AGY, rules);
	}

	@Test
	@DisplayName("the root carries the registration, the permissions, the hook and a link to the sign-in")
	void rootIsComplete() throws Exception {
		Path root = signedIn(List.of("mcp(*)", "read_file(*)")).prepare();

		assertThat(Files.readString(root.resolve(".gemini/config/mcp_config.json")))
				.contains("\"serverUrl\" : \"http://127.0.0.1:8721/mcp\"")
				.contains("\"Authorization\" : \"Bearer 0123456789abcdef0123456789abcdef\"");
		assertThat(Files.readString(root.resolve(".gemini/antigravity-cli/settings.json")))
				.contains("\"allow\":[\"mcp(*)\",\"read_file(*)\"]")
				// Not "strict": that denies every tool needing confirmation and never reads the
				// allow-list, so the child could answer but reach nothing.
				.contains("\"toolPermission\":\"request-review\"");
		assertThat(Files.readString(root.resolve(".gemini/config/hooks.json")))
				.contains("\"matcher\":\"run_command\"")
				.contains("block-trading-agy.py");
		Path link = root.resolve(ChildRootService.TOKEN_FILE);
		assertThat(Files.isSymbolicLink(link)).as("a reference to the sign-in, never a copy").isTrue();
		assertThat(Files.readSymbolicLink(link))
				.isEqualTo(this.userHome.resolve(ChildRootService.TOKEN_FILE).toAbsolutePath());
	}

	@Test
	@DisplayName("a database credential registers the pinned read-only server, and stays out of the file")
	void databaseIsRegisteredWithoutItsCredential() throws Exception {
		Path token = this.userHome.resolve(ChildRootService.TOKEN_FILE);
		Files.createDirectories(token.getParent());
		Files.writeString(token, "not-a-real-token");
		String secret = "mongodb+srv://chat-ro:hunter2@cluster.example.net/agent-scalable";
		Path root = new ChildRootService(this.userHome, SHARED_HOOK, SKILLS, registration(secret),
				AGY, List.of()).prepare();

		String config = Files.readString(root.resolve(".gemini/config/mcp_config.json"));
		assertThat(config).contains("\"MongoDB\"").contains("mongodb-mcp-server@2.1.1")
				.contains("\"--readOnly\"").contains("\"MDB_MCP_READ_ONLY\" : \"true\"");
		assertThat(config).as("the credential rides in the environment, never in a file")
				.doesNotContain("hunter2").doesNotContain("chat-ro");
	}

	@Test
	@DisplayName("the child's skills link the repository's playbooks, so a playbook edit is live at once")
	void skillsPointAtTheRepositoryTree() throws Exception {
		Path root = signedIn(List.of()).prepare();

		Path skills = root.resolve(".gemini/config/skills");
		try (Stream<Path> entries = Files.list(skills)) {
			assertThat(entries.map(entry -> entry.getFileName().toString()).sorted().toList())
					.as("the five playbooks and nothing else from the tree")
					.containsExactly("instruct", "market-report", "portfolio", "portfolio-report", "research");
		}
		Path portfolio = skills.resolve("portfolio");
		assertThat(Files.isSymbolicLink(portfolio)).as("a link, never a copy").isTrue();
		assertThat(Files.readSymbolicLink(portfolio)).isEqualTo(SKILLS.resolve("portfolio").toAbsolutePath());
		// Through both links: the child's entry, then the tree's own link to the playbook.
		assertThat(Files.readString(portfolio.resolve("SKILL.md"))).startsWith("---\nname: portfolio\n");
	}

	@Test
	@DisplayName("a skill in the tree that is not a playbook, such as a development tool's, never reaches chat")
	void onlyPlaybooksReachTheChild(@TempDir Path tree) throws Exception {
		Path playbooks = Files.createDirectories(tree.resolve("playbooks"));
		Files.writeString(playbooks.resolve("portfolio.md"), "---\nname: portfolio\n---\n");
		Path skills = Files.createDirectories(tree.resolve("skills"));
		Files.createDirectories(skills.resolve("portfolio"));
		Files.createSymbolicLink(skills.resolve("portfolio").resolve("SKILL.md"),
				Path.of("..", "..", "playbooks", "portfolio.md"));
		Files.createDirectories(skills.resolve("openspec-propose"));
		Files.writeString(skills.resolve("openspec-propose").resolve("SKILL.md"),
				"---\nname: openspec-propose\nallowed-tools: Bash(openspec:*)\n---\n");

		signedIn(List.of());
		Path root = new ChildRootService(this.userHome, SHARED_HOOK, skills, registration(""), AGY, List.of())
				.prepare();

		try (Stream<Path> entries = Files.list(root.resolve(".gemini/config/skills"))) {
			assertThat(entries.map(entry -> entry.getFileName().toString()).toList()).containsExactly("portfolio");
		}
	}

	@Test
	@DisplayName("the child runs in an empty directory of its own, never in this repository")
	void workspaceIsEmptyAndItsOwn() throws Exception {
		ChildRootService service = signedIn(List.of());
		Path root = service.prepare();

		// Asked a real question it listed the working directory first; pointed at the repository
		// that is a directory full of things it has no business reading.
		assertThat(service.workspace()).isDirectory().isEqualTo(root.resolve("workspace"));
		assertThat(Files.list(service.workspace())).isEmpty();
		assertThat(service.workspace().toAbsolutePath())
				.as("never the repository the server runs from")
				.isNotEqualTo(Path.of("").toAbsolutePath());
	}

	@Test
	@DisplayName("a missing block-trading hook costs the provider, not the application context")
	void missingHookIsNamedByPrepare() {
		// Constructed while the provider beans are built: a throw there closes the whole context
		// and stops the monitor, the digest and the MCP server. prepare() is what the registry
		// catches, so this is where a broken checkout has to surface.
		Path absent = Path.of("hooks", "no-such-hook.py");

		ChildRootService broken = new ChildRootService(this.userHome, absent, SKILLS,
				registration(""), AGY, List.of());

		assertThatThrownBy(broken::prepare)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("block-trading hook is missing")
				.hasMessageContaining("unavailable");
	}

	@Test
	@DisplayName("without the user's sign-in file the provider is unavailable, and says what to do")
	void missingSignInIsNamed() {
		ChildRootService notSignedIn = new ChildRootService(this.userHome, SHARED_HOOK, SKILLS,
				registration(""), AGY, List.of());

		assertThatThrownBy(notSignedIn::prepare)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("antigravity-oauth-token")
				.hasMessageContaining("unavailable");
	}

	/** Runs the provisioned hook as agy would: the payload on stdin, the verdict on stdout. */
	private static String hook(Path root, String payload, Path denialLog) throws Exception {
		ProcessBuilder builder = new ProcessBuilder("python3",
				root.resolve(".gemini/config/block-trading-agy.py").toString());
		builder.environment().put(CliBackendService.DENIAL_LOG, denialLog.toString());
		Process process = builder.start();
		process.getOutputStream().write(payload.getBytes());
		process.getOutputStream().close();
		String out = new String(process.getInputStream().readAllBytes());
		assertThat(process.waitFor()).isZero();
		return out;
	}

	@Test
	@DisplayName("the hook denies a trade through the shell, and records that it did")
	void hookDeniesATradeAndRecordsIt() throws Exception {
		Path root = signedIn(List.of()).prepare();
		Path denials = Files.createTempFile("denials-", ".log");

		String verdict = hook(root, """
				{"toolCall": {"name": "run_command", "args": {"CommandLine":
				"cd /tmp && sc broker trade buy --isin DE000 --qty 1", "Cwd": "/tmp"}}}""",
				denials);

		assertThat(verdict).contains("\"decision\": \"deny\"").contains("brokerage account");
		assertThat(Files.readAllLines(denials)).containsExactly("run_command");
	}

	@Test
	@DisplayName("a harmless shell command is allowed, and nothing is recorded")
	void hookAllowsAHarmlessCommand() throws Exception {
		Path root = signedIn(List.of()).prepare();
		Path denials = Files.createTempFile("denials-", ".log");

		String verdict = hook(root,
				"{\"toolCall\": {\"name\": \"run_command\", \"args\": {\"CommandLine\": \"echo hi\"}}}",
				denials);

		assertThat(verdict).contains("\"decision\": \"allow\"");
		assertThat(Files.readAllLines(denials)).isEmpty();
	}

	@Test
	@DisplayName("a tool this hook does not judge gets no verdict, rather than a grant it cannot justify")
	void hookAbstainsOnEverythingButTheShell() throws Exception {
		// The hook is registered against run_command alone, so nothing else reaches it today.
		// An explicit allow here would be an opinion with no grounds, and one a CLI may read as
		// a grant that skips permissions.allow — the list that decides what chat may call.
		Path root = signedIn(List.of()).prepare();
		Path denials = Files.createTempFile("denials-", ".log");

		String verdict = hook(root,
				"{\"toolCall\": {\"name\": \"view_file\", \"args\": {\"AbsolutePath\": \"/x\"}}}",
				denials);

		assertThat(verdict).isEmpty();
		assertThat(Files.readAllLines(denials)).isEmpty();
	}

	@Test
	@DisplayName("a denial log that cannot be written still leaves the call refused")
	void hookDeniesEvenWhenItCannotRecord() throws Exception {
		// Every deny path records before it answers. An exception there would exit on a traceback
		// with nothing on stdout, which the CLI reads as a non-blocking error — the audit line
		// lost AND the call allowed through. Only the line may be lost.
		Path root = signedIn(List.of()).prepare();
		Path unwritable = Files.createTempDirectory("denials-");

		assertThat(hook(root, "not json at all", unwritable)).contains("\"decision\": \"deny\"");
	}

	@Test
	@DisplayName("an unreadable tool call is denied rather than waved through")
	void hookFailsClosed() throws Exception {
		Path root = signedIn(List.of()).prepare();
		Path denials = Files.createTempFile("denials-", ".log");

		assertThat(hook(root, "not json at all", denials)).contains("\"decision\": \"deny\"");
		assertThat(Files.readAllLines(denials)).containsExactly("unparseable-tool-call");
	}

	@Test
	@DisplayName("the environment for the child names the root as HOME")
	void environmentUsesTheRoot() throws Exception {
		Path root = signedIn(List.of()).prepare();

		Map<String, String> environment = AntigravityBackendService
				.environmentFor("bash", List.of("bash"), root).environment();

		assertThat(environment).containsEntry("HOME", root.toString())
				.containsEntry("DBUS_SESSION_BUS_ADDRESS", "unix:path=/nonexistent/bus");
	}

	@Test
	@DisplayName("a rule carrying a quote is escaped, not spliced into broken JSON")
	void permissionRulesAreEscaped() throws Exception {
		// Spliced by hand, one quote produced malformed JSON: agy fell back to its own defaults
		// and refused every MCP call, with nothing anywhere naming a configuration error.
		Path root = signedIn(List.of("mcp(scalable/\"odd\")")).prepare();

		String settings = Files.readString(root.resolve(".gemini/antigravity-cli/settings.json"));
		assertThat(new tools.jackson.databind.ObjectMapper().readTree(settings)
				.path("permissions").path("allow").get(0).asString())
				.isEqualTo("mcp(scalable/\"odd\")");
	}

	@Test
	@DisplayName("a hook or a workspace the host cleared away is built again, not trusted to be there")
	void clearedFilesAreRebuilt() throws Exception {
		ChildRootService service = signedIn(List.of("mcp(*)"));
		Path root = service.prepare();
		Path hooks = root.resolve(".gemini/config/hooks.json");
		String before = Files.readString(hooks);
		Files.delete(hooks);
		Files.delete(service.workspace());

		service.prepare();

		assertThat(Files.readString(hooks)).isEqualTo(before);
		assertThat(service.workspace()).isEmptyDirectory();
	}

	@Test
	@DisplayName("a root cleared away whole comes back owner-only: the registration inside carries the token")
	void rebuiltRootIsOwnerOnly() throws Exception {
		ChildRootService service = signedIn(List.of("mcp(*)"));
		Path root = service.prepare();
		try (var files = Files.walk(root)) {
			for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
				Files.delete(file);
			}
		}

		service.prepare();

		assertThat(java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(root)))
				.isEqualTo("rwx------");
	}
}
