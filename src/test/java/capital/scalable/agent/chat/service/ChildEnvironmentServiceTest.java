package capital.scalable.agent.chat.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The child can run what it is allowed to run, and cannot find the broker CLI however the
 * server's own PATH is laid out — including with {@code sc} beside the CLI in one directory,
 * which is where a brew install would put it.
 */
class ChildEnvironmentServiceTest {

	@TempDir
	Path installed;

	private Path executable(String name) throws IOException {
		Path file = this.installed.resolve(name);
		Files.writeString(file, "#!/bin/sh\necho " + name + "\n");
		assertThat(file.toFile().setExecutable(true)).isTrue();
		return file;
	}

	/** What `command -v` finds for the child: the only evidence that counts. */
	private static int lookupExitCode(ChildEnvironmentService environment, String name)
			throws Exception {
		ProcessBuilder builder = new ProcessBuilder("/bin/sh", "-c", "command -v " + name);
		builder.environment().clear();
		builder.environment().putAll(environment.environment());
		return builder.start().waitFor();
	}

	@Test
	@DisplayName("the allowed executables resolve for the child; the broker CLI beside them does not")
	void brokerIsUnreachableEvenBesideTheCli() throws Exception {
		Path claude = executable("claude");
		executable("sc");

		ChildEnvironmentService environment = new ChildEnvironmentService("claude",
				List.of("claude"), Map.of(), List.of(this.installed));

		assertThat(environment.resolveForChild("claude")).isPresent();
		assertThat(Files.readSymbolicLink(environment.resolveForChild("claude").get()))
				.isEqualTo(claude.toAbsolutePath());
		assertThat(environment.resolveForChild("sc")).as("same directory, not allowed").isEmpty();
		assertThat(lookupExitCode(environment, "claude")).isZero();
		assertThat(lookupExitCode(environment, "sc")).as("`command -v sc` must fail").isNotZero();
	}

	@Test
	@DisplayName("PATH names the private directory and nothing else")
	void pathIsTheOneDirectory() throws Exception {
		executable("claude");
		ChildEnvironmentService environment = new ChildEnvironmentService("claude",
				List.of("claude"), Map.of(), List.of(this.installed));

		Map<String, String> child = environment.environment();

		assertThat(child.get("PATH")).isEqualTo(environment.prepare().toString());
		assertThat(child.get("PATH")).doesNotContain(":");
		assertThat(child).as("the rest of the environment is inherited").containsKey("HOME");
	}

	@Test
	@DisplayName("the agent's database credential is never inherited; chat's read-only one is handed in")
	void writerCredentialIsWithheld() throws Exception {
		executable("claude");
		ChildEnvironmentService bare = new ChildEnvironmentService("claude", List.of("claude"),
				Map.of(), List.of(this.installed));
		ChildEnvironmentService reading = new ChildEnvironmentService("claude", List.of("claude"),
				Map.of(McpRegistrationService.CONNECTION_STRING, "mongodb://chat-ro@localhost/x"),
				List.of(this.installed));

		// Whatever the server's own environment carries under these names, the child sees none
		// of it: the writer string is the one credential a chat answer must never hold.
		assertThat(bare.environment()).doesNotContainKeys("MONGO_URI",
				McpRegistrationService.CONNECTION_STRING);
		assertThat(reading.environment()).doesNotContainKey("MONGO_URI")
				.containsEntry(McpRegistrationService.CONNECTION_STRING, "mongodb://chat-ro@localhost/x");
	}

	@Test
	@DisplayName("a missing executable fails naming it, before any answer is attempted")
	void missingExecutableIsNamed() throws Exception {
		executable("claude");
		ChildEnvironmentService environment = new ChildEnvironmentService("claude",
				List.of("claude", "npx"), Map.of(), List.of(this.installed));

		assertThatThrownBy(environment::prepare)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("`npx`")
				.hasMessageContaining("agent.chat.providers");
	}

	@Test
	@DisplayName("an absolute command is run as given and needs no link")
	void absoluteCommandNeedsNoLink() throws Exception {
		Path fake = executable("fake-cli");
		ChildEnvironmentService environment = new ChildEnvironmentService(fake.toString(),
				List.of(), Map.of(), List.of(this.installed));

		assertThat(environment.executable()).isEqualTo(fake);
		assertThat(environment.resolveForChild("fake-cli")).isEmpty();
	}

	@Test
	@DisplayName("a link the host cleared away is made again")
	void clearedLinkIsRebuilt() throws Exception {
		executable("claude");
		ChildEnvironmentService environment = new ChildEnvironmentService("claude",
				List.of("claude"), Map.of(), List.of(this.installed));
		Files.delete(environment.prepare().resolve("claude"));

		assertThat(environment.executable()).exists();
	}
}
