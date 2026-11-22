package capital.scalable.agent.console;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class ConsoleTimingFilterTest {

	private static void run(long millis, CapturedOutput output) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/console/settings/confirm");
		request.setLocalPort(7100);
		request.addParameter("code", "123456");
		new ConsoleTimingFilter(7100).doFilter(request, new MockHttpServletResponse(), (req, res) -> {
			try {
				Thread.sleep(millis);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		});
	}

	@Test
	@DisplayName("a request over a second is logged with its path and time, never its parameters")
	void slowIsLogged(CapturedOutput output) throws Exception {
		run(1100, output);

		assertThat(output).contains("Slow console request: POST /console/settings/confirm took")
				.doesNotContain("123456");
	}

	@Test
	@DisplayName("a quick one is not")
	void quickIsQuiet(CapturedOutput output) throws Exception {
		run(0, output);

		assertThat(output).doesNotContain("Slow console request");
	}
}
