package capital.scalable.agent.chat.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * One source in the standard shape, two readers: Claude Code takes the files as they are, and
 * the translation for {@code agy} carries every server across with its placeholders expanded.
 *
 * <p>The database credential is in neither; it is the guard, and it rides in the environment.
 */
class McpRegistrationServiceTest {

	/** Chat's own registrations, one per CLI — the project's .mcp.json is not chat's. */
	private static final Path CLAUDE = Path.of("mcp/chat/claude.json");

	private static final Path AGY = Path.of("mcp/chat/antigravity.json");

	private static final String SECRET = "mongodb+srv://chat-ro:hunter2@cluster.example.net/agent-scalable";

	private static McpRegistrationService registration(String uri) {
		return new McpRegistrationService(uri, Map.of("AGENT_TOKEN", "tok-0123"));
	}

	@Test
	@DisplayName("without a credential the database server is still declared, but carries none")
	void noCredentialMeansNoEnvironment() {
		McpRegistrationService none = registration("");

		assertThat(none.hasDatabase()).isFalse();
		assertThat(none.databaseEnvironment()).isEmpty();
		// Declared either way: the registration is per CLI now, so there is no file to withhold.
		assertThat(none.nativeRegistration(AGY)).contains("\"scalable\"").contains("MongoDB");
	}

	@Test
	@DisplayName("the checked-in database registration is pinned and read-only, and holds no credential")
	void databaseRegistrationIsPinnedAndReadOnly() throws Exception {
		String shipped = Files.readString(CLAUDE);

		assertThat(shipped).contains("\"MongoDB\"").contains("\"--readOnly\"")
				.contains("\"MDB_MCP_READ_ONLY\": \"true\"");
		assertThat(shipped).as("a process holding a credential must not run whatever npm serves")
				.containsPattern("mongodb-mcp-server@\\d+\\.\\d+\\.\\d+").doesNotContain("@latest");
		assertThat(shipped).as("the credential rides in the environment, never in a file")
				.doesNotContain("mongodb+srv").doesNotContain("MDB_MCP_CONNECTION_STRING");
	}

	@Test
	@DisplayName("with a credential both files are read, and the child's environment carries the credential")
	void credentialAddsTheDatabase() {
		McpRegistrationService reading = registration(SECRET);

		assertThat(reading.databaseEnvironment())
				.containsExactly(Map.entry(McpRegistrationService.CONNECTION_STRING, SECRET));
		String agy = reading.nativeRegistration(AGY);
		assertThat(agy).contains("\"serverUrl\" : \"http://127.0.0.1:8721/mcp\"")
				.contains("\"Authorization\" : \"Bearer tok-0123\"")
				.contains("\"command\" : \"npx\"").contains("\"--readOnly\"")
				.contains("\"MDB_MCP_READ_ONLY\" : \"true\"").contains("\"disabled\" : false");
		assertThat(agy).doesNotContain("hunter2").doesNotContain("${");
	}

	@Test
	@DisplayName("both registrations declare the same servers, since the duplication is by hand")
	void theTwoFormatsAgree() throws Exception {
		// The two files are kept in step by hand, so nothing but this test notices a server added
		// to one and forgotten in the other.
		assertThat(names(AGY)).containsExactlyInAnyOrderElementsOf(names(CLAUDE));
	}

	/** The server names a registration declares, whatever shape the entries take. */
	private static java.util.Set<String> names(Path file) throws Exception {
		var servers = new tools.jackson.databind.ObjectMapper()
				.readTree(Files.readString(file)).path("mcpServers");
		var found = new java.util.LinkedHashSet<String>();
		servers.propertyNames().forEach(found::add);
		return found;
	}

	@Test
	@DisplayName("a placeholder the environment cannot expand fails, rather than reaching the server literally")
	void unresolvedPlaceholderFails(@TempDir Path dir) throws Exception {
		Path agent = dir.resolve(".mcp.json");
		Files.writeString(agent, "{\"mcpServers\": {\"scalable\": {\"type\": \"http\", "
				+ "\"url\": \"http://127.0.0.1:1/mcp\", \"headers\": {\"Authorization\": "
				+ "\"Bearer ${NOT_SET}\"}}}}");

		Path agy = dir.resolve("antigravity.json");
		Files.writeString(agy, "{\"mcpServers\": {\"scalable\": {\"serverUrl\": "
				+ "\"http://127.0.0.1:1/mcp\", \"headers\": {\"Authorization\": "
				+ "\"Bearer ${NOT_SET}\"}}}}");

		assertThatThrownBy(() -> new McpRegistrationService("", Map.of()).nativeRegistration(agy))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("${NOT_SET}");
	}
}
