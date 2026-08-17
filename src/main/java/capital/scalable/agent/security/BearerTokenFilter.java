package capital.scalable.agent.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;

import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects any request that does not carry the configured bearer token.
 *
 * <p>Runs before anything that could reach the broker, so an unauthenticated caller never
 * causes a subprocess to be created or a session to be touched.
 */
public class BearerTokenFilter extends OncePerRequestFilter {

	private static final String PREFIX = "Bearer ";

	private final byte[] expected;

	public BearerTokenFilter(String token) {
		this.expected = token.getBytes(StandardCharsets.UTF_8);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		if (!presented(request)) {
			// No detail: a rejection should not help someone work out what was wrong.
			response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
			return;
		}
		chain.doFilter(request, response);
	}

	private boolean presented(HttpServletRequest request) {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (Objects.isNull(header) || !header.startsWith(PREFIX)) {
			return false;
		}
		byte[] offered = header.substring(PREFIX.length()).getBytes(StandardCharsets.UTF_8);
		// Constant-time: a length-dependent or short-circuiting compare leaks the token
		// one byte at a time to anything that can measure the response.
		return MessageDigest.isEqual(this.expected, offered);
	}
}
