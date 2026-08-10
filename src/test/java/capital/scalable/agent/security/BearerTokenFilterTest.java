package capital.scalable.agent.security;

import jakarta.servlet.FilterChain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Every case is a way an unauthenticated caller could have reached the broker.
 */
class BearerTokenFilterTest {

	private static final String TOKEN = "0123456789abcdef0123456789abcdef";

	private final BearerTokenFilter filter = new BearerTokenFilter(TOKEN);

	private MockHttpServletResponse run(String authorization) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
		if (authorization != null) {
			request.addHeader(HttpHeaders.AUTHORIZATION, authorization);
		}
		MockHttpServletResponse response = new MockHttpServletResponse();
		FilterChain chain = mock(FilterChain.class);
		this.filter.doFilter(request, response, chain);
		if (response.getStatus() == 200) {
			verify(chain).doFilter(request, response);
		}
		else {
			verify(chain, never()).doFilter(request, response);
		}
		return response;
	}

	@Test
	@DisplayName("the correct token is let through")
	void correctTokenPasses() throws Exception {
		assertThat(run("Bearer " + TOKEN).getStatus()).isEqualTo(200);
	}

	@Test
	@DisplayName("a missing header is rejected, and the chain never runs")
	void missingHeaderIsRejected() throws Exception {
		assertThat(run(null).getStatus()).isEqualTo(401);
	}

	@Test
	@DisplayName("a wrong token is rejected")
	void wrongTokenIsRejected() throws Exception {
		assertThat(run("Bearer " + "f".repeat(TOKEN.length())).getStatus()).isEqualTo(401);
	}

	@Test
	@DisplayName("a token of the wrong length is rejected")
	void truncatedTokenIsRejected() throws Exception {
		assertThat(run("Bearer " + TOKEN.substring(0, 16)).getStatus()).isEqualTo(401);
	}

	@Test
	@DisplayName("the right value under the wrong scheme is rejected")
	void wrongSchemeIsRejected() throws Exception {
		assertThat(run("Basic " + TOKEN).getStatus()).isEqualTo(401);
		assertThat(run(TOKEN).getStatus()).isEqualTo(401);
	}

	@Test
	@DisplayName("the scheme is matched case-sensitively rather than loosely")
	void loweredSchemeIsRejected() throws Exception {
		assertThat(run("bearer " + TOKEN).getStatus()).isEqualTo(401);
	}

	@Test
	@DisplayName("an empty token is rejected")
	void emptyTokenIsRejected() throws Exception {
		assertThat(run("Bearer ").getStatus()).isEqualTo(401);
	}

	@Test
	@DisplayName("the rejection says nothing about what was wrong")
	void rejectionLeaksNothing() throws Exception {
		assertThat(run("Bearer wrong").getErrorMessage()).isNullOrEmpty();
	}
}
