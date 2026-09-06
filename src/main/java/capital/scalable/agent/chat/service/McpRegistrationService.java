package capital.scalable.agent.chat.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The MCP servers a chat child may reach, one checked-in file per CLI.
 *
 * <p>Each file declares every server chat is given, in the shape its own CLI reads:
 * {@code mcp/chat/claude.json} and {@code mcp/chat/antigravity.json}.
 *
 * <p>The same servers are therefore declared once per format. The duplication is deliberate: the
 * translation this class used to perform was a guess about a format the project does not own.
 *
 * <p>The project's own {@code .mcp.json} is not among them. That file belongs to the user's
 * interactive sessions; no chat child reads it, and {@code --strict-mcp-config} makes sure of it.
 *
 * <p>Claude Code expands {@code ${VAR}} itself and is handed its file's path. agy cannot, so its
 * file is read here, its placeholders filled, and the result written into the child's own home.
 *
 * <p>The database credential is in neither file. It rides in the child's environment under the
 * name the server reads, and it is the read-only user's string, never the agent's writer.
 */
public class McpRegistrationService {

	/** The variable the database server reads its connection string from. */
	public static final String CONNECTION_STRING = "MDB_MCP_CONNECTION_STRING";

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");

	private final String databaseUri;

	private final Map<String, String> variables;

	/**
	 * @param databaseUri the read-only user's connection string, or blank for no database
	 * @param variables what {@code ${VAR}} placeholders expand to for the CLI that cannot
	 *     expand them itself
	 */
	public McpRegistrationService(String databaseUri, Map<String, String> variables) {
		this.databaseUri = Objects.requireNonNullElse(databaseUri, "").strip();
		this.variables = Map.copyOf(variables);
	}

	/** Whether chat holds a database credential at all. The server is registered either way. */
	public boolean hasDatabase() {
		return !this.databaseUri.isBlank();
	}

	/** What the child's environment carries for the database server: the read-only credential. */
	public Map<String, String> databaseEnvironment() {
		return hasDatabase() ? Map.of(CONNECTION_STRING, this.databaseUri) : Map.of();
	}

	/**
	 * A registration written in another CLI's own shape, read and handed over as-is.
	 *
	 * <p>Checked in rather than translated: the same servers are declared once per format, and the
	 * duplication is deliberate — a translation would be a standing guess about a format this
	 * project does not own.
	 *
	 * <p>Only the {@code ${VAR}} placeholders are filled, because that CLI cannot fill them
	 * itself and the token must never be committed.
	 */
	public String nativeRegistration(Path file) {
		JsonNode declared = read(file).path("mcpServers");
		// Loudly, as an unresolved ${VAR} already fails: a renamed or misspelled key would
		// otherwise write {"mcpServers": {}} and hand the child a CLI with no tools at all,
		// which answers from the model's head and looks like a working provider.
		if (!declared.isObject() || declared.isEmpty()) {
			throw new IllegalStateException(file + " declares no MCP server under \"mcpServers\"");
		}
		ObjectNode servers = MAPPER.createObjectNode();
		declared.propertyNames().forEach(name -> servers.set(name, expandAll(declared.get(name))));
		ObjectNode out = MAPPER.createObjectNode();
		out.set("mcpServers", servers);
		return out.toPrettyString() + "\n";
	}


	/**
	 * Every string in a subtree with its placeholders filled; anything not a string is carried
	 * over untouched. Recursive because a server entry nests — {@code headers}, {@code env} and
	 * {@code args} hang off it, and a flat pass coerced those objects to strings.
	 */
	private JsonNode expandAll(JsonNode node) {
		if (node.isObject()) {
			ObjectNode out = MAPPER.createObjectNode();
			node.propertyNames().forEach(key -> out.set(key, expandAll(node.get(key))));
			return out;
		}
		if (node.isArray()) {
			var out = MAPPER.createArrayNode();
			node.forEach(item -> out.add(expandAll(item)));
			return out;
		}
		return node.isString() ? MAPPER.getNodeFactory().textNode(expand(node.asString())) : node;
	}

	/** Every placeholder must resolve: a header sent with a literal {@code ${AGENT_TOKEN}} is a 401. */
	private String expand(String text) {
		Matcher matcher = PLACEHOLDER.matcher(text);
		StringBuilder out = new StringBuilder();
		while (matcher.find()) {
			String value = this.variables.get(matcher.group(1));
			if (Objects.isNull(value)) {
				throw new IllegalStateException("the MCP registration names ${" + matcher.group(1)
						+ "}, which is not set in this server's environment");
			}
			matcher.appendReplacement(out, Matcher.quoteReplacement(value));
		}
		matcher.appendTail(out);
		return out.toString();
	}

	private static JsonNode read(Path file) {
		try {
			return MAPPER.readTree(Files.readString(file));
		}
		catch (IOException | RuntimeException ex) {
			throw new IllegalStateException("the MCP registration " + file + " could not be read: "
					+ ex.getMessage(), ex);
		}
	}
}
