package capital.scalable.agent.chat.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the chat child inherits none of the server's own secrets")
class ChildEnvironmentWithholdsSecretsTest {

	/** What the child needs: the bearer token its .mcp.json expands. */
	private static final Set<String> HANDED_ON = Set.of("AGENT_TOKEN");

	@Test
	@DisplayName("every variable application.yaml reads, bar the bearer token, is withheld")
	void everyServerSecretIsWithheld() throws IOException {
		String yaml = Files.readString(Path.of("src/main/resources/application.yaml"));
		Matcher variable = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]+)").matcher(yaml);
		Set<String> read = new TreeSet<>();
		while (variable.find()) {
			read.add(variable.group(1));
		}
		read.removeAll(HANDED_ON);
		read.remove("VARIABLE");

		assertThat(read).as("the scan found the server's variables").contains("TELEGRAM_BOT_TOKEN");
		assertThat(ChildEnvironmentService.WITHHELD).containsAll(read);
	}
}
