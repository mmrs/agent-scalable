package capital.scalable.agent.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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
 * undetected until the first prod launch — which is cutover, on the machine that is meant to start
 * monitoring a real account, at the moment when a stack trace is least welcome.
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
	@ValueSource(strings = { "application.yaml", "application-dev.yaml", "application-prod.yaml",
			"instruments.yaml" })
	@DisplayName("every profile file parses into properties")
	void everyProfileFileParses(String name) throws IOException {
		assertThat(load(name).getSource()).isNotNull();
	}

	@Test
	@DisplayName("the instrument table has one home, and application.yaml imports it")
	void instrumentTableIsImportedFromItsOwnFile() throws IOException {
		// Binding is relaxed: were the import line lost, agent.instruments would bind empty and
		// earnings lookups would go dark while everything appeared to work.
		assertThat(load("application.yaml").getProperty("spring.config.import[0]").toString())
				.isEqualTo("classpath:instruments.yaml");
		assertThat(load("application.yaml").getProperty("agent.instruments[0].isin"))
				.as("the table must not creep back into application.yaml — one home")
				.isNull();

		PropertySource<?> instruments = load("instruments.yaml");
		assertThat(instruments.getProperty("agent.instruments[0].isin")).isNotNull();
		assertThat(instruments.getProperty("agent.instruments[0].finance-symbol")).isNotNull();
	}

	@Test
	@DisplayName("a tracked profile carries no credential variable — only the one that is not a secret")
	void trackedProfilesCarryNoCredentials() throws IOException {
		// The split this configuration exists to make: application.yaml declares each secret as
		// ${VARIABLE}, the tracked profile supplies only what is not a credential, and the
		// gitignored secrets file supplies the rest. A localhost URI has no password, so it is
		// visible on purpose; a bearer token in a tracked file would be committed and packaged
		// into the jar, which is the failure this asserts cannot happen quietly.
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
		java.util.regex.Matcher declared =
				java.util.regex.Pattern.compile("\\$\\{([A-Z][A-Z0-9_]+)[:}]").matcher(parent);

		String dev = Files.readString(Path.of("secret", "dev.yaml.example"));
		String prod = Files.readString(Path.of("secret", "prod.yaml.example"));
		String devProfile = Files.readString(Path.of("src/main/resources/application-dev.yaml"));

		List<String> unexplained = new java.util.ArrayList<>();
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
		// database, present on neither side and therefore invisible. It may name the database —
		// that is not a credential and not a host — but the connection itself must stay a
		// reference that a profile or a secret resolves.
		assertThat(base.getProperty("spring.mongodb.uri").toString())
				.as("the base file must not pin a concrete host")
				.startsWith("${MONGO_URI");
		assertThat(base.getProperty("spring.mongodb.database")).isEqualTo("agent-scalable");
	}

	@Test
	@DisplayName("a launch that names no profile is a development launch")
	void defaultProfileIsDev() throws IOException {
		assertThat(load("application.yaml").getProperty("spring.profiles.default")).isEqualTo("dev");
	}

	@Test
	@DisplayName("the chat section is complete enough to bind, so an absent key fails here")
	void chatKeysArePresent() throws IOException {
		PropertySource<?> base = load("application.yaml");

		// ChatProperties declares each of these @NotNull, so a missing one fails the context at
		// startup rather than defaulting. Checked here too, because the context tests all boot the
		// same file and would fail with a validation message that names one key at a time.
		for (String key : List.of("enabled", "backend", "model", "redact", "format", "header",
				"header-cache", "expire-replies-after", "audit", "audit-file", "poll-timeout",
				"answer-timeout", "reply-timeout", "error-backoff", "claude.command")) {
			assertThat(base.getProperty("agent.chat." + key))
					.as("agent.chat.%s is bound as required and must be present", key)
					.isNotNull();
		}
	}

	@Test
	@DisplayName("the chat allow-list keeps --allowedTools last")
	void allowedToolsStaysLast() throws IOException {
		PropertySource<?> base = load("application.yaml");

		List<String> args = new java.util.ArrayList<>();
		for (int i = 0; base.getProperty("agent.chat.claude.extra-args[" + i + "]") != null; i++) {
			args.add(base.getProperty("agent.chat.claude.extra-args[" + i + "]").toString());
		}

		// --allowedTools is variadic: it swallows every token after it. A flag appended below the
		// tool names would be read as another tool name and silently do nothing.
		assertThat(args).isNotEmpty();
		assertThat(args.indexOf("--allowedTools"))
				.as("nothing may follow the tool names except more tool names")
				.isZero();
		assertThat(args).as("the skills open by loading WebSearch through ToolSearch")
				.contains("ToolSearch");
		assertThat(args).as("chat reaches the portfolio through MCP, never the broker CLI")
				.doesNotContain("Bash");
	}
}
