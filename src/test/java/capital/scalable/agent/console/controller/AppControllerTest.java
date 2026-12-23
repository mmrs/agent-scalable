package capital.scalable.agent.console.controller;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppControllerTest {

	@Test
	@DisplayName("the page's base address carries the path the console is published under")
	void baseCarriesThePrefix() throws Exception {
		// The real page, so a changed base tag there fails here and not on a phone.
		byte[] page = Files.readAllBytes(Path.of("frontend/src/index.html"));
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setContextPath("/agent-scalable");

		String shown = new AppController(new ByteArrayResource(page)).app(request).getBody();

		assertThat(new String(page, StandardCharsets.UTF_8)).contains("<base href=\"/console/app/\">");
		assertThat(shown).contains("<base href=\"/agent-scalable/console/app/\">");
	}

	@Test
	@DisplayName("a run without the built front end answers not found")
	void notBuilt() {
		AppController app = new AppController(new ClassPathResource("static/no-such-page.html"));

		assertThatThrownBy(() -> app.app(new MockHttpServletRequest())).isInstanceOf(ResponseStatusException.class);
	}
}
