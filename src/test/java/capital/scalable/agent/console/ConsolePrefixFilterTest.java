package capital.scalable.agent.console;

import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.util.WebUtils;

import static org.assertj.core.api.Assertions.assertThat;

class ConsolePrefixFilterTest {

	private static final int PORT = 7100;

	private static HttpServletRequest seen(String uri, int port) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
		request.setServletPath(uri);
		request.setLocalPort(port);
		request.setServerPort(port);
		AtomicReference<HttpServletRequest> passed = new AtomicReference<>();
		new ConsolePrefixFilter(PORT, "/agent-scalable").doFilter(request, new MockHttpServletResponse(),
				(req, res) -> passed.set((HttpServletRequest) req));
		return passed.get();
	}

	@Test
	@DisplayName("a request Funnel stripped reads as if it arrived under the prefix")
	void strippedGainsThePrefix() throws Exception {
		HttpServletRequest request = seen("/console/login", PORT);

		assertThat(request.getContextPath()).isEqualTo("/agent-scalable");
		assertThat(request.getRequestURI()).isEqualTo("/agent-scalable/console/login");
		assertThat(request.getServletPath()).isEqualTo("/console/login");
		assertThat(request.getRequestURL().toString()).isEqualTo("http://localhost:7100/agent-scalable/console/login");
	}

	@Test
	@DisplayName("a request that already carries it, as on a development run, ends in the same shape")
	void carriedKeepsItOnce() throws Exception {
		HttpServletRequest request = seen("/agent-scalable/console/login", PORT);

		assertThat(request.getContextPath()).isEqualTo("/agent-scalable");
		assertThat(request.getRequestURI()).isEqualTo("/agent-scalable/console/login");
		assertThat(request.getServletPath()).isEqualTo("/console/login");
		assertThat(request.getRequestURL().toString()).isEqualTo("http://localhost:7100/agent-scalable/console/login");
	}

	@Test
	@DisplayName("a path that only starts with the same letters is not taken for the prefix")
	void lookalikeIsNotThePrefix() throws Exception {
		assertThat(seen("/agent-scalable-other/x", PORT).getRequestURI())
				.isEqualTo("/agent-scalable/agent-scalable-other/x");
	}

	@Test
	@DisplayName("the error page is drawn under the prefix too, so its links do not leave the console")
	void errorDispatchGainsThePrefix() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
		request.setServletPath("/error");
		request.setLocalPort(PORT);
		request.setAttribute(WebUtils.ERROR_REQUEST_URI_ATTRIBUTE, "/console/nope");
		AtomicReference<HttpServletRequest> passed = new AtomicReference<>();

		new ConsolePrefixFilter(PORT, "/agent-scalable").doFilter(request, new MockHttpServletResponse(),
				(req, res) -> passed.set((HttpServletRequest) req));

		assertThat(passed.get().getContextPath()).isEqualTo("/agent-scalable");
	}

	@Test
	@DisplayName("another port is left alone")
	void otherPortUntouched() throws Exception {
		HttpServletRequest request = seen("/mcp", 8721);

		assertThat(request.getContextPath()).isEmpty();
		assertThat(request.getRequestURI()).isEqualTo("/mcp");
	}

	@Test
	@DisplayName("a response already on its way gets no error page put into it")
	void leavesACommittedResponseAlone() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
		request.setLocalPort(PORT);
		MockHttpServletResponse response = new MockHttpServletResponse();
		response.setCommitted(true);
		MockFilterChain chain = new MockFilterChain();

		new ConsolePrefixFilter(PORT, "/agent-scalable").doFilter(request, response, chain);

		assertThat(chain.getRequest()).isNull();
	}
}
