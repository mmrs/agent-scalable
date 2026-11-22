package capital.scalable.agent.platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What Funnel publishes is the console, and only the console.
 *
 * <p>The target in {@code systemd/host/console-funnel.conf} is a copy of the console's address and
 * port. If it drifted to MCP's port, the bearer token would be the only thing between the internet
 * and the broker.
 */
class ConsoleFunnelMatchesConfigTest {

	private static final Path FUNNEL = Path.of("systemd/host/console-funnel.conf");

	private static final Path CONFIG = Path.of("src/main/resources/application.yaml");

	@Test
	@DisplayName("Funnel forwards to the console's configured address and port")
	void targetIsTheConsole() throws IOException {
		String target = value(Files.readString(FUNNEL), "^TARGET=(\\S+)$");
		String yaml = Files.readString(CONFIG);
		String console = yaml.substring(yaml.indexOf("\n  console:\n"));
		String address = value(console, "^    address: (\\S+)$");
		String port = value(console, "^    port: (\\d+)$");

		assertThat(target).isEqualTo("http://" + address + ":" + port);
	}

	@Test
	@DisplayName("Funnel mounts the console at spring.application.name, the name it publishes under")
	void mountIsThePrefix() throws IOException {
		String mount = value(Files.readString(FUNNEL), "^MOUNT=(\\S+)$");
		String yaml = Files.readString(CONFIG);
		String name = value(yaml.substring(yaml.indexOf("\n  application:\n")), "^    name: (\\S+)$");

		assertThat(mount).isEqualTo("/" + name);
	}

	@Test
	@DisplayName("Funnel never names MCP's port")
	void neverMcp() throws IOException {
		String yaml = Files.readString(CONFIG);
		String mcpPort = value(yaml.substring(yaml.indexOf("\nserver:\n")), "^  port: (\\d+)$");

		assertThat(Files.readString(FUNNEL)).doesNotContain(":" + mcpPort);
	}

	private static String value(String text, String pattern) {
		Matcher matcher = Pattern.compile(pattern, Pattern.MULTILINE).matcher(text);
		assertThat(matcher.find()).as("%s in the file", pattern).isTrue();
		return matcher.group(1);
	}
}
