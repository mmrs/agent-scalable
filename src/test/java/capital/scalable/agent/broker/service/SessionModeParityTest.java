package capital.scalable.agent.broker.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.broker.service.SessionModeDetectorService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Both systems read the same {@code sc whoami} payload the same way.
 *
 * <p>Session mode is a safety claim rather than a number: the project forbids asserting READ-ONLY
 * without having checked. The inference has five branches — boolean flag, string flag, mode string,
 * granted scopes, then UNKNOWN — and none of them were compared between the two implementations.
 *
 * <p>Regenerate with {@code python3 tests/parity.py --freeze}.
 */
class SessionModeParityTest {

	private static final Path BASELINE =
			Path.of("tests", "baselines", "mode", "whoami.json").toAbsolutePath().normalize();

	@Test
	@DisplayName("every frozen whoami shape reads the same")
	void modeMatchesThePythonBaseline() throws IOException {
		assertThat(BASELINE).isRegularFile();
		ObjectMapper mapper = new ObjectMapper();
		JsonNode cases = mapper.readTree(Files.readString(BASELINE)).get("cases");
		assertThat(cases.size()).isPositive();

		cases.propertyNames().forEach(name -> {
			JsonNode expected = cases.get(name);
			SessionModeDetectorService.Status status =
					new SessionModeDetectorService().fromWhoami(expected.get("payload"));

			assertThat(status.session().label())
					.as("%s: %s", name, expected.get("payload"))
					.isEqualTo(expected.get("mode").asString());
		});
	}
}
