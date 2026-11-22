package capital.scalable.agent.console;

import java.io.IOException;
import java.time.Duration;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import lombok.extern.slf4j.Slf4j;

import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Logs a console request that took longer than a second: its method, path and time, never a
 * parameter, so a page that feels stuck on a phone can be told apart from a slow server.
 */
@Slf4j
public class ConsoleTimingFilter extends OncePerRequestFilter {

	private static final Duration SLOW = Duration.ofSeconds(1);

	private final int port;

	public ConsoleTimingFilter(int port) {
		this.port = port;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return request.getLocalPort() != this.port;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		long started = System.nanoTime();
		try {
			chain.doFilter(request, response);
		}
		finally {
			Duration took = Duration.ofNanos(System.nanoTime() - started);
			if (took.compareTo(SLOW) > 0) {
				log.info("Slow console request: {} {} took {} ms", request.getMethod(),
						request.getRequestURI(), took.toMillis());
			}
		}
	}
}
