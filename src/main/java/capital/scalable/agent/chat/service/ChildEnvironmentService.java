package capital.scalable.agent.chat.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The environment a chat child runs in: a PATH naming one private directory, which holds links
 * to exactly the executables the child needs and nothing else.
 *
 * <p>An allow-list, not an exclusion. "Everything except the broker's directory" works only by
 * accident of where things are installed, and the house rule is to install through brew — which
 * would put {@code sc} beside the CLI the day it gains a formula.
 *
 * <p>Naming what the child may run does not depend on where anything else lives.
 *
 * <p>Built on first use, not at construction: a context that never runs the bridge — every
 * test, a machine without the CLI — need not have the executables installed. The bridge
 * prepares it before starting and refuses to start naming whatever is missing.
 */
public class ChildEnvironmentService {

	/**
	 * Where a supervised service's minimal PATH may not reach, searched after it.
	 *
	 * <p>Only for resolving the links. The child itself sees none of these directories.
	 */
	private static final List<String> SEARCH_PREFIXES = List.of(
			"/opt/homebrew/bin", "/opt/homebrew/sbin",
			"/usr/local/bin", "/usr/local/sbin",
			"/home/linuxbrew/.linuxbrew/bin", "/home/linuxbrew/.linuxbrew/sbin",
			System.getProperty("user.home") + "/.local/bin");

	private final String command;

	private final List<String> executables;

	private final List<Path> searchPath;

	/** Variables set for the child beyond PATH — an unreachable bus address, a root of its own. */
	private final Map<String, String> overrides;

	private Path bin;

	/**
	 * @param command the CLI to run — a bare name, resolved like the rest, or an absolute path,
	 *     which is run as given and needs no link
	 * @param executables the names the child may resolve; the command's own name is implied
	 */
	public ChildEnvironmentService(String command, List<String> executables) {
		this(command, executables, Map.of(), parentSearchPath());
	}

	/** As above, with variables the child gets that the server does not have or has differently. */
	public ChildEnvironmentService(String command, List<String> executables,
			Map<String, String> overrides) {
		this(command, executables, overrides, parentSearchPath());
	}

	/** As above, resolving against the given directories only — how a test lays out a PATH. */
	ChildEnvironmentService(String command, List<String> executables, Map<String, String> overrides,
			List<Path> searchPath) {
		this.command = command;
		List<String> names = new ArrayList<>(executables);
		if (!isAbsolute(command) && !names.contains(command)) {
			names.add(0, command);
		}
		this.executables = List.copyOf(names);
		this.overrides = Map.copyOf(overrides);
		this.searchPath = List.copyOf(searchPath);
	}

	private static boolean isAbsolute(String command) {
		return command.startsWith("/");
	}

	/**
	 * Builds the private directory once, and again if part of it has gone, or says which
	 * executable it could not find.
	 *
	 * @throws IllegalStateException naming the first missing executable — the caller decides
	 *     whether that ends startup or one answer
	 */
	public synchronized Path prepare() {
		// Checked, not assumed: the host clears old files under its temp directory while this runs.
		if (Objects.nonNull(this.bin) && this.executables.stream()
				.allMatch(name -> Files.isSymbolicLink(this.bin.resolve(name)))) {
			return this.bin;
		}
		// Resolved before anything is created. The registry retries this on every question, so a
		// provider whose CLI is not installed would otherwise leak a directory and a shutdown
		// hook per question for as long as it stays missing.
		Map<String, Path> targets = new LinkedHashMap<>();
		for (String name : this.executables) {
			targets.put(name, find(name).orElseThrow(() -> new IllegalStateException(
					"the chat child needs `" + name + "` and nothing on this server's PATH "
							+ "provides it — install it, or drop it from the provider's "
							+ "`executables` under agent.chat.providers")));
		}
		Path directory;
		try {
			directory = Files.createTempDirectory("agent-chat-bin-");
			// deleteOnExit() cannot remove a directory with links in it; the shutdown hook can.
			ChildRootService.deleteOnShutdown(directory);
			for (Map.Entry<String, Path> target : targets.entrySet()) {
				Path link = directory.resolve(target.getKey());
				Files.createSymbolicLink(link, target.getValue());
				link.toFile().deleteOnExit();
			}
		}
		catch (IOException ex) {
			throw new IllegalStateException("the chat child's bin directory could not be built: "
					+ ex.getMessage(), ex);
		}
		this.bin = directory;
		return directory;
	}

	/** The command to launch: the configured absolute path as given, or its link. */
	public Path executable() {
		return isAbsolute(this.command) ? Path.of(this.command) : prepare().resolve(this.command);
	}

	/**
	 * The child's environment: the server's own, minus what is withheld, plus the provider's
	 * overrides, with PATH replaced by the private directory.
	 *
	 * <p>Inherited rather than emptied — the CLI needs most of it to run at all. The perimeter is
	 * the other three: PATH decides which binaries exist, {@link #WITHHELD} which credentials do
	 * not, and the overrides which home and which database string the child gets.
	 */
	public Map<String, String> environment() {
		Map<String, String> environment = new LinkedHashMap<>(System.getenv());
		WITHHELD.forEach(environment::remove);
		environment.putAll(this.overrides);
		environment.put("PATH", prepare().toString());
		return environment;
	}

	/**
	 * Never inherited: the agent's own database credential, and the string the user's
	 * interactive database server reads. A chat child that reads the database does so as the
	 * read-only user configured for it, handed in as an override under the second name.
	 *
	 * <p>Nor any other secret the server is started with: the chat model reads web pages, and a
	 * page that talks it into reading its own environment must find nothing there to send. Named,
	 * not matched by pattern, so the CLIs' own credentials stay; AGENT_TOKEN stays for .mcp.json.
	 */
	static final List<String> WITHHELD = List.of("MONGO_URI",
			McpRegistrationService.CONNECTION_STRING, "MONGO_CHAT_URI", "TELEGRAM_BOT_TOKEN",
			"TELEGRAM_CHAT_ID", "FINNHUB_API_KEY", "CONSOLE_EMAIL", "CONSOLE_MAIL_USER",
			"CONSOLE_MAIL_PASSWORD", "CONSOLE_PUBLIC_URL", "REPORTS_USER", "REPORTS_PASSWORD",
			"PUSH_VAPID_PUBLIC_KEY", "PUSH_VAPID_PRIVATE_KEY", "PUSH_VAPID_SUBJECT");

	/**
	 * Where {@code name} resolves for the child, or empty: what a test asks to prove the broker
	 * executable is unreachable, however the server's own PATH happens to be laid out.
	 */
	public Optional<Path> resolveForChild(String name) {
		Path candidate = prepare().resolve(name);
		return Files.isExecutable(candidate) ? Optional.of(candidate) : Optional.empty();
	}

	/** The server's own view: PATH, then the install prefixes a minimal PATH may lack. */
	private static List<Path> parentSearchPath() {
		List<Path> directories = new ArrayList<>();
		String path = System.getenv("PATH");
		if (Objects.nonNull(path)) {
			for (String entry : path.split(":")) {
				if (!entry.isBlank()) {
					directories.add(Path.of(entry));
				}
			}
		}
		SEARCH_PREFIXES.forEach(prefix -> directories.add(Path.of(prefix)));
		return directories;
	}

	private Optional<Path> find(String name) {
		for (Path directory : this.searchPath) {
			Path candidate = directory.resolve(name);
			if (Files.isExecutable(candidate) && !Files.isDirectory(candidate)) {
				return Optional.of(candidate.toAbsolutePath());
			}
		}
		return Optional.empty();
	}
}
