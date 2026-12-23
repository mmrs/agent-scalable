package capital.scalable.agent.console.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ConsoleControllerTest {

	private final ConsoleController controller = new ConsoleController();

	@Test
	@DisplayName("the console's root opens the Reports page")
	void rootOpensReports() {
		assertThat(this.controller.root()).isEqualTo("redirect:/console/reports");
	}

	@Test
	@DisplayName("the old combined briefs address leads to the Research briefs")
	void briefsRedirect() {
		assertThat(this.controller.briefs()).isEqualTo("redirect:/console/research");
	}
}
