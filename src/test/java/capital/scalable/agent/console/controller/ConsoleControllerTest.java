package capital.scalable.agent.console.controller;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.reports.service.ReportArchiveService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConsoleControllerTest {

	@TempDir
	Path root;

	private ConsoleController controller() {
		ReportArchiveService archive = mock(ReportArchiveService.class);
		when(archive.root()).thenReturn(this.root);
		return new ConsoleController(archive);
	}

	@Test
	@DisplayName("the archive's index is served as the directory's page, not forwarded, so no published name is lost")
	void servesTheIndex() throws Exception {
		Files.writeString(this.root.resolve("index.html"), "<h1>Reports</h1>");

		var response = controller().reportIndex();

		assertThat(response.getStatusCode().value()).isEqualTo(200);
		assertThat(response.getHeaders().getContentType()).hasToString("text/html");
		assertThat(response.getBody().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
				.isEqualTo("<h1>Reports</h1>");
	}

	@Test
	@DisplayName("an archive with no index yet answers not found")
	void noIndex() {
		assertThat(controller().reportIndex().getStatusCode().value()).isEqualTo(404);
	}
}
