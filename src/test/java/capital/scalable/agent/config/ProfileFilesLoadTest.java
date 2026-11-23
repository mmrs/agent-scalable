package capital.scalable.agent.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The profile files parse, and parse into the keys they are supposed to.
 *
 * <p>{@code application-prod.yaml} is loaded by nothing until the day it matters. Every test in
 * this suite runs on the default profile, so a stray tab or a mis-indented key there would sit
 * undetected until the first prod launch.
 *
 * <p>That is cutover, on the machine that is meant to start monitoring a real account, at the
 * moment when a stack trace is least welcome.
 *
 * <p>Parsed with Spring's own loader rather than a YAML library, because the question is not
 * whether the file is valid YAML but whether Spring reads the properties out of it that the guards
 * and the profiles depend on.
 */
class ProfileFilesLoadTest {

	private static final YamlPropertySourceLoader LOADER = new YamlPropertySourceLoader();

	/**
	 * Read from {@code src/main/resources} on disk, not from the classpath.
	 *
	 * <p>Deliberate: {@code src/test/resources/application-dev.yaml} shadows the real profile
	 * during tests, so a classpath lookup here would assert against the test copy and this file
	 * would stop testing anything that ships — while still passing.
	 */
	private static PropertySource<?> load(String name) throws IOException {
		List<PropertySource<?>> sources = LOADER.load(name,
				new FileSystemResource("src/main/resources/" + name));
		assertThat(sources).as("%s produced no property source at all", name).isNotEmpty();
		return sources.get(0);
	}

	@ParameterizedTest
	@ValueSource(strings = { "application.yaml", "application-dev.yaml", "application-prod.yaml" })
	@DisplayName("every profile file parses into properties")
	void everyProfileFileParses(String name) throws IOException {
		assertThat(load(name).getSource()).isNotNull();
	}

	@Test
	@DisplayName("the instrument table is not configuration any more")
	void instrumentTableIsNotBoundFromYaml() throws IOException {
		// It lives in the `instruments` collection, seeded by M002SeedInstruments. A table that
		// crept back into a property file would be a second source of truth for a mute, and the two
		// would disagree silently — which is the failure the move was made to end.
		PropertySource<?> application = load("application.yaml");

		assertThat(application.getProperty("agent.instruments[0].isin")).isNull();
		assertThat(application.getProperty("spring.config.import[0]")).isNull();
		assertThat(load("settings-seed.yaml").getProperty("agent.instruments[0].isin")).isNull();
		assertThat(load("settings-seed.yaml").getProperty("agent.instrument-table.refresh"))
				.as("the table's refresh window is a tunable and must be declared, not defaulted")
				.isNotNull();
	}

	@Test
	@DisplayName("a tracked profile carries no credential variable — only the one that is not a secret")
	void trackedProfilesCarryNoCredentials() throws IOException {
		// The split this configuration exists to make: application.yaml declares each secret as
		// ${VARIABLE}, the tracked profile supplies only what is not a credential, and the
		// gitignored secrets file supplies the rest.
		//
		// A localhost URI has no password, so it is visible on purpose; a bearer token in a tracked
		// file would be committed and packaged into the jar — the failure this asserts cannot
		// happen quietly.
		PropertySource<?> dev = load("application-dev.yaml");

		assertThat(dev.getProperty("MONGO_URI").toString())
				.as("development must never reach the cloud tier")
				.contains("localhost").contains("agent-scalable");

		for (String secret : List.of("AGENT_TOKEN", "TELEGRAM_BOT_TOKEN", "TELEGRAM_CHAT_ID",
				"FINNHUB_API_KEY")) {
			assertThat(dev.getProperty(secret))
					.as("%s is a credential and must not appear in a tracked profile", secret)
					.isNull();
			assertThat(load("application-prod.yaml").getProperty(secret))
					.as("%s is a credential and must not appear in a tracked profile", secret)
					.isNull();
		}
	}

	@Test
	@DisplayName("the secrets templates name every variable the parent refers to")
	void templatesNameEveryVariable() throws IOException {
		// A variable added to application.yaml and forgotten in the templates leaves an operator
		// with a placeholder error and nothing telling them which value is missing. The templates
		// are the only place the full set is written down.
		String parent = Files.readString(Path.of("src/main/resources/application.yaml"));
		Matcher declared =
				Pattern.compile("\\$\\{([A-Z][A-Z0-9_]+)[:}]").matcher(parent);

		String dev = Files.readString(Path.of("secret", "dev.yaml.example"));
		String prod = Files.readString(Path.of("secret", "prod.yaml.example"));
		String devProfile = Files.readString(Path.of("src/main/resources/application-dev.yaml"));

		List<String> unexplained = new ArrayList<>();
		int found = 0;
		while (declared.find()) {
			found++;
			String variable = declared.group(1);
			boolean named = prod.contains(variable)
					|| dev.contains(variable) || devProfile.contains(variable);
			if (!named) {
				unexplained.add(variable);
			}
		}

		assertThat(found).as("the parent must declare variables at all").isGreaterThan(3);
		assertThat(unexplained)
				.as("declared in application.yaml but named nowhere an operator would look:%n  %s",
						String.join("%n  ", unexplained))
				.isEmpty();
	}

	@Test
	@DisplayName("prod names no database, so the URI can only come from a secret")
	void prodCarriesNoUri() throws IOException {
		PropertySource<?> prod = load("application-prod.yaml");

		// This file is tracked and packaged into the jar. A URI here would be a committed
		// credential, which is why the guard rather than this file is the enforcement.
		assertThat(prod.getProperty("spring.mongodb.uri"))
				.as("a tracked file must never carry the Atlas URI")
				.isNull();
		assertThat(prod.getProperty("spring.config.import[0]").toString())
				.contains("optional:file:").contains("secret/prod.yaml");
	}

	@Test
	@DisplayName("the base file pins no host of its own — only a variable and a database name")
	void baseNamesAVariableRatherThanAHost() throws IOException {
		PropertySource<?> base = load("application.yaml");

		// It once pinned 127.0.0.1/agent, which made a forgotten profile write silently to a third
		// database, present on neither side and therefore invisible.
		//
		// It may name the database — that is not a credential and not a host — but the connection
		// itself must stay a reference that a profile or a secret resolves.
		assertThat(base.getProperty("spring.mongodb.uri").toString())
				.as("the base file must not pin a concrete host")
				.startsWith("${MONGO_URI");
		assertThat(base.getProperty("spring.mongodb.database")).isEqualTo("agent-scalable");
	}

	@Test
	@DisplayName("a launch that names no profile is not quietly turned into a development one")
	void thereIsNoDefaultProfile() throws IOException {
		// It defaulted to dev, and ProdDatabaseGuard is @Profile("prod") — so a jar launched
		// without --spring.profiles.active became a development agent with nothing to say so.
		assertThat(load("application.yaml").getProperty("spring.profiles.default"))
				.as("no profile must fail the launch, not silently select dev")
				.isNull();
	}

	@Test
	@DisplayName("the URI carries no default, so an unset MONGO_URI cannot bind to nothing")
	void baseUriHasNoFallback() throws IOException {
		// "${MONGO_URI:}" bound to empty and started anyway, on in-memory repositories: a real
		// account monitored and nothing persisted. Unresolvable is what ends that launch.
		assertThat(load("application.yaml").getProperty("spring.mongodb.uri").toString())
				.as("an empty default is still a value, and it binds")
				.isEqualTo("${MONGO_URI}");
	}

	@Test
	@DisplayName("the chat section is complete enough to bind, so an absent key fails here")
	void chatKeysArePresent() throws IOException {
		PropertySource<?> base = load("application.yaml");

		// ChatProperties declares each of these @NotNull, so a missing one fails the context at
		// startup rather than defaulting. Checked here too, because the context tests all boot the
		// same file and would fail with a validation message that names one key at a time.
		for (String key : List.of("enabled", "default-provider", "redact", "format", "header",
				"header-cache", "expire-replies-after", "audit", "audit-retention",
				"poll-timeout", "answer-timeout", "reply-timeout", "error-backoff",
				"providers.claude.cli", "providers.claude.command", "providers.claude.model",
				"providers.antigravity.cli", "providers.antigravity.command",
				"providers.antigravity.model")) {
			assertThat(base.getProperty("agent.chat." + key))
					.as("agent.chat.%s is bound as required and must be present", key)
					.isNotNull();
		}
	}

	@Test
	@DisplayName("every provider can run the stdio MCP servers it is registered with")
	void providersCanRunTheirStdioServers() throws IOException {
		PropertySource<?> base = load("application.yaml");
		// One registration per CLI, each declaring every server that CLI's child is given.
		//
		// The command a stdio server is spawned as must be on that provider's executables list,
		// or its PATH cannot find it: the server is registered, never starts, and reads
		// downstream as a tool that was merely refused.
		for (String provider : List.of("claude", "antigravity")) {
			String shipped = Files.readString(Path.of("mcp", "chat", provider + ".json"));
			assertThat(shipped).as("%s's registration declares the stdio server", provider)
					.contains("npx");
			List<String> executables = new ArrayList<>();
			String prefix = "agent.chat.providers." + provider + ".executables[";
			for (int i = 0; base.getProperty(prefix + i + "]") != null; i++) {
				executables.add(base.getProperty(prefix + i + "]").toString());
			}
			// `sh` with them: npx installs the package before running it, and a dependency's
			// install script spawns a shell.
			//
			// Without it npm dies with "spawn sh ENOENT" and the CLI waits for a server
			// that never starts — indistinguishable downstream from a refused tool.
			assertThat(executables).as("%s must be able to spawn the database server", provider)
					.contains("npx", "node", "sh");
		}
	}

	@Test
	@DisplayName("the chat allow-list keeps --allowedTools last")
	void allowedToolsStaysLast() throws IOException {
		PropertySource<?> base = load("application.yaml");

		List<String> args = new ArrayList<>();
		for (int i = 0; base.getProperty("agent.chat.providers.claude.extra-args[" + i + "]") != null; i++) {
			args.add(base.getProperty("agent.chat.providers.claude.extra-args[" + i + "]").toString());
		}

		// --allowedTools is variadic: it swallows every token after it. A flag appended below
		// the tool names would be read as another tool name and silently do nothing — the flag
		// would not apply, and nothing would say so.
		//
		// Asserted as the property itself rather than by position: other flags precede the tool
		// names, and pinning --allowedTools to index 0 would forbid every future flag rather than
		// the mistake this was written to catch.
		assertThat(args).isNotEmpty();
		int allowed = args.indexOf("--allowedTools");
		assertThat(allowed).as("the allow-list flag must be present").isNotNegative();
		assertThat(args.subList(allowed + 1, args.size()))
				.as("nothing may follow the tool names except more tool names")
				.noneMatch(entry -> entry.startsWith("--"));
		assertThat(args).as("the skills open by loading WebSearch through ToolSearch")
				.contains("ToolSearch");
		assertThat(args.subList(allowed + 1, args.size()))
				.as("chat reaches the portfolio through MCP, never the broker CLI")
				.doesNotContain("Bash");
		int disallowed = args.indexOf("--disallowedTools");
		assertThat(disallowed).as("Bash is refused outright, not only left off the allow-list")
				.isNotNegative().isLessThan(allowed);
		assertThat(args.get(disallowed + 1)).isEqualTo("Bash");
	}
}
