package capital.scalable.agent.safety;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the push hook in a throwaway repository, with a stand-in for gitleaks. Nothing is pushed. */
class PrePushHookTest {

	private static final String NOREPLY = "dev@users.noreply.github.com";

	@TempDir
	Path repo;

	@BeforeEach
	void repositoryWithAPublishedMain() throws Exception {
		Files.createDirectory(repo.resolve("stub"));
		Path gitleaks = Files.writeString(repo.resolve("stub/gitleaks"), "#!/bin/sh\nexit 0\n");
		assertThat(gitleaks.toFile().setExecutable(true)).isTrue();
		git("init", "-q", "-b", "main");
		commit(NOREPLY, "first");
		git("update-ref", "refs/remotes/origin/main", "HEAD");
	}

	@Test
	@DisplayName("a clean branch goes out")
	void cleanBranch() throws Exception {
		commit(NOREPLY, "change");
		assertThat(push("refs/heads/topic")).isEqualTo("exit 0");
	}

	@Test
	@DisplayName("main is refused")
	void main() throws Exception {
		assertThat(push("refs/heads/main")).contains("only through a pull request").endsWith("exit 1");
	}

	@Test
	@DisplayName("a branch from another history is refused")
	void otherHistory() throws Exception {
		git("checkout", "-q", "--orphan", "other");
		commit(NOREPLY, "old");
		assertThat(push("refs/heads/other")).contains("does not start from").endsWith("exit 1");
	}

	@Test
	@DisplayName("a personal email is refused")
	void personalEmail() throws Exception {
		commit("dev@example.com", "change");
		assertThat(push("refs/heads/topic")).contains("personal email").endsWith("exit 1");
	}

	@Test
	@DisplayName("private data is refused, in a file or in a message")
	void privateData() throws Exception {
		Files.writeString(repo.resolve(".git/private-patterns"), "my-host\n");
		commit(NOREPLY, "reach My-Host");
		assertThat(push("refs/heads/topic")).contains("private data").endsWith("exit 1");
	}

	@Test
	@DisplayName("a secret gitleaks finds is refused")
	void secret() throws Exception {
		Files.writeString(repo.resolve("stub/gitleaks"), "#!/bin/sh\nexit 1\n");
		commit(NOREPLY, "change");
		assertThat(push("refs/heads/topic")).contains("found a secret").endsWith("exit 1");
	}

	private void commit(String email, String text) throws Exception {
		Files.writeString(repo.resolve("file"), text + "\n");
		git("add", "file");
		git("-c", "user.name=dev", "-c", "user.email=" + email, "-c", "commit.gpgsign=false",
				"commit", "-q", "-m", text);
	}

	private String push(String ref) throws Exception {
		String sha = git("rev-parse", "HEAD").lines().findFirst().orElseThrow();
		return run(List.of(Path.of("hooks/pre-push").toAbsolutePath().toString()),
				"refs/heads/x " + sha + " " + ref + " " + "0".repeat(40) + "\n");
	}

	private String git(String... args) throws Exception {
		var command = new ArrayList<>(List.of("git"));
		command.addAll(List.of(args));
		String out = run(command, "");
		assertThat(out).endsWith("exit 0");
		return out;
	}

	private String run(List<String> command, String input) throws IOException, InterruptedException {
		ProcessBuilder builder = new ProcessBuilder(command).directory(repo.toFile())
				.redirectErrorStream(true);
		builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
		builder.environment().merge("PATH", repo.resolve("stub").toString(), (path, stub) -> stub + ":" + path);
		Process process = builder.start();
		try (var in = process.getOutputStream()) {
			in.write(input.getBytes(StandardCharsets.UTF_8));
		}
		String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		return out + "exit " + process.waitFor();
	}

}
