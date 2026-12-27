package capital.scalable.agent.safety;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the repository's shell hook as the CLI does. Nothing here runs a command. */
class BlockTradingHookTest {

	@ParameterizedTest
	@DisplayName("a trading or login command is denied however it is composed")
	@ValueSource(strings = {
			"sc broker trade buy",
			"cd /tmp && sc broker trade buy",
			"bash -c \"sc broker trade buy\"",
			"sc broker \\\ntrade buy",
			"sc broker tr''ade buy",
			"sc broker tr\\ade buy",
			"s=sc; $s broker trade buy",
			"s=/usr/bin/sc; ${s} broker trade",
			"v=broker; s=sc; $s $v trade",
			"\"$SC\" broker sell",
	})
	void denied(String command) throws Exception {
		assertThat(hook(command)).contains("\"deny\"");
	}

	@ParameterizedTest
	@DisplayName("an ordinary command passes")
	@ValueSource(strings = {
			"sc broker holdings",
			"sc broker holdings && echo login",
			"./sc-agent buy",
			"git log --grep=trade",
			"x=scripts; echo $x trade",
	})
	void allowed(String command) throws Exception {
		assertThat(hook(command)).isEmpty();
	}

	private static String hook(String command) throws IOException, InterruptedException {
		Process process = new ProcessBuilder("python3", "-B", "hooks/block-trading.py").start();
		try (var in = process.getOutputStream()) {
			in.write(new ObjectMapper().createObjectNode()
					.put("tool_name", "Bash")
					.set("tool_input", new ObjectMapper().createObjectNode().put("command", command))
					.toString().getBytes(StandardCharsets.UTF_8));
		}
		String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		assertThat(process.waitFor()).isZero();
		return out;
	}

}
