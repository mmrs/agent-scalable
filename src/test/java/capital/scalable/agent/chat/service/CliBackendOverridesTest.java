package capital.scalable.agent.chat.service;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.exception.BackendException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("a run's model and effort replace the configured ones and touch nothing else")
class CliBackendOverridesTest {

	private static final List<String> CLAUDE = List.of("claude", "-p", "--effort", "medium",
			"--disallowedTools", "Bash", "--allowedTools", "mcp__scalable__portfolio_status");

	@Test
	@DisplayName("the configured effort is replaced in place, ahead of the variadic tool list")
	void replacedInPlace() {
		assertThat(CliBackendService.withEffort(CLAUDE, "high")).containsExactly("claude", "-p",
				"--effort", "high", "--disallowedTools", "Bash", "--allowedTools",
				"mcp__scalable__portfolio_status");
	}

	@Test
	@DisplayName("none configured: inserted before --allowedTools, never after it")
	void insertedBeforeTheToolList() {
		assertThat(CliBackendService.withEffort(List.of("claude", "--allowedTools", "x"), "low"))
				.containsExactly("claude", "--effort", "low", "--allowedTools", "x");
		assertThat(CliBackendService.withEffort(List.of("agy", "-p", "q"), "xhigh"))
				.containsExactly("agy", "-p", "q", "--effort", "xhigh");
	}

	@Test
	@DisplayName("no effort leaves the argv as configured; an unknown one is refused")
	void noneOrUnknown() {
		assertThat(CliBackendService.withEffort(CLAUDE, null)).isEqualTo(CLAUDE);
		assertThat(CliBackendService.withEffort(CLAUDE, " ")).isEqualTo(CLAUDE);
		assertThatThrownBy(() -> CliBackendService.withEffort(CLAUDE, "max --allowedTools Bash"))
				.isInstanceOf(BackendException.class);
	}

	@Test
	@DisplayName("a report model replaces the --model value and nothing else; a non-name is refused")
	void modelReplaced() {
		List<String> agy = List.of("agy", "-p", "q", "--model", "gemini-4-hydrogen", "--effort", "low");
		assertThat(CliBackendService.withModel(agy, "gemini-4-pro")).containsExactly("agy", "-p", "q",
				"--model", "gemini-4-pro", "--effort", "low");
		assertThat(CliBackendService.withModel(agy, null)).isEqualTo(agy);
		assertThat(CliBackendService.withModel(agy, "claude-sonnet-5-5[1m]")).contains("claude-sonnet-5-5[1m]");
		assertThatThrownBy(() -> CliBackendService.withModel(agy, "--allowedTools"))
				.isInstanceOf(BackendException.class);
		assertThatThrownBy(() -> CliBackendService.withModel(List.of("agy", "-p", "q"), "x"))
				.isInstanceOf(BackendException.class);
	}
}
