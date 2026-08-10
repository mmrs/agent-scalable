package capital.scalable.agent.broker.client;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The argument vector is where a value could smuggle in a subcommand, so these are safety tests
 * rather than formatting ones.
 */
class ScCommandLineTest {

	private static List<String> argv(String command) {
		return new ScCommandLine("sc", command).argv();
	}

	@Test
	@DisplayName("a multi-word command becomes separate arguments, never one string")
	void multiWordCommandSplits() {
		assertThat(argv("broker holdings"))
				.containsExactly("sc", "broker", "holdings", "--json");
	}

	@Test
	@DisplayName("flags become kebab-case options with their values as separate arguments")
	void flagsBecomeOptions() {
		List<String> argv = new ScCommandLine("sc", "broker chart")
				.flag("isin", "US0378331005")
				.flag("page_size", 100)
				.argv();

		assertThat(argv).containsExactly("sc", "broker", "chart",
				"--isin", "US0378331005", "--page-size", "100", "--json");
	}

	@Test
	@DisplayName("every call asks for JSON, because the envelope is the contract")
	void alwaysRequestsJson() {
		assertThat(argv("whoami")).endsWith("--json");
	}

	@Test
	@DisplayName("a boolean flag is passed bare, and a false one is omitted entirely")
	void booleanFlags() {
		assertThat(new ScCommandLine("sc", "whoami").flag("verbose", true).argv())
				.contains("--verbose");
		assertThat(new ScCommandLine("sc", "whoami").flag("verbose", false).argv())
				.doesNotContain("--verbose");
	}

	@Test
	@DisplayName("a null value drops the flag rather than passing the word 'null'")
	void nullFlagsAreDropped() {
		assertThat(new ScCommandLine("sc", "whoami").flag("cursor", null).argv())
				.doesNotContain("--cursor", "null");
	}

	@Test
	@DisplayName("a value containing a subcommand stays one argument and is never interpreted")
	void valuesCannotSmuggleSubcommands() {
		// The shape of the API is what prevents this: there is no positional slot, and no shell
		// parses the vector, so the whole string arrives as a single --isin value.
		String hostile = "US0378331005 broker trade buy";
		List<String> argv = new ScCommandLine("sc", "broker quote").flag("isin", hostile).argv();

		assertThat(argv).containsSequence("--isin", hostile);
		assertThat(argv).doesNotContain("trade", "buy");
		assertThat(argv.stream().filter(hostile::equals)).hasSize(1);
	}

	@Test
	@DisplayName("shell metacharacters in a value are inert, because no shell is involved")
	void shellMetacharactersAreInert() {
		String hostile = "x; sc broker trade buy && echo pwned";
		List<String> argv = new ScCommandLine("sc", "broker quote").flag("isin", hostile).argv();

		assertThat(argv).containsSequence("--isin", hostile);
		assertThat(argv).noneMatch(arg -> arg.equals("&&") || arg.equals(";"));
	}

	@Test
	@DisplayName("underscores in a flag name become dashes")
	void underscoresBecomeDashes() {
		assertThat(ScCommandLine.toOption("cash_breakdown")).isEqualTo("--cash-breakdown");
	}
}
