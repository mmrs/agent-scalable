package capital.scalable.agent.console;

import java.util.Objects;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Paths as the console means them, whatever prefix it is published under.
 *
 * <p>Behind a named Funnel mount the request carries the prefix as its context path. A path checked
 * or redirected to by hand goes through here; links built by templates and Spring's own redirects
 * add the prefix themselves.
 */
public final class ConsolePaths {

	private ConsolePaths() {
	}

	/**
	 * The path the console is published under: {@code /} and {@code spring.application.name}, so
	 * apps sharing a host each take their own name. Empty when the name is.
	 */
	public static String prefixFor(String applicationName) {
		String name = Objects.toString(applicationName, "").strip();
		if (!name.matches("[A-Za-z0-9._-]*")) {
			throw new IllegalStateException("spring.application.name '" + name
					+ "' cannot be a path segment; the console is published under it");
		}
		return name.isEmpty() ? "" : "/" + name;
	}

	/** The path inside the console: {@code /console/settings}, with any prefix taken off. */
	public static String within(HttpServletRequest request) {
		String uri = request.getRequestURI();
		String context = request.getContextPath();
		return uri.startsWith(context) ? uri.substring(context.length()) : uri;
	}

	/** Where to send the browser for a console path: the prefix, then the path. */
	public static String to(HttpServletRequest request, String path) {
		return request.getContextPath() + path;
	}
}
