package capital.scalable.agent.console;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Publishes the console under a name, such as {@code /agent-scalable}, beside other apps on one host.
 *
 * <p>Funnel strips its mount path and says nothing of it, so the console's links would point at
 * the host's root. On the console's port, when a prefix is set, each request reads as if it arrived
 * under it: the context path every template link, form and Spring redirect already carries.
 *
 * <p>A request that already carries the prefix, as one does with no Funnel in front (a development
 * run, or the port asked directly), keeps its path and has the prefix taken out of the servlet path,
 * so both arrive in the same shape and the links it is sent back work.
 */
public class ConsolePrefixFilter extends OncePerRequestFilter {

	private final int port;

	private final String prefix;

	public ConsolePrefixFilter(int port, String prefix) {
		this.port = port;
		this.prefix = prefix;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return this.prefix.isEmpty() || request.getLocalPort() != this.port;
	}

	/** The error page's own links (back to the reports, Settings) need the prefix as much as any page's. */
	@Override
	protected boolean shouldNotFilterErrorDispatch() {
		return false;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		if (response.isCommitted()) {
			return;   // Tomcat including the error page in a live line that broke: too late to show one
		}
		chain.doFilter(new Prefixed(request, this.prefix), response);
	}

	private static final class Prefixed extends HttpServletRequestWrapper {

		private final String prefix;

		/** Whether the request arrived under the prefix rather than with it stripped. */
		private final boolean carried;

		Prefixed(HttpServletRequest request, String prefix) {
			super(request);
			this.prefix = prefix;
			String uri = request.getRequestURI();
			this.carried = uri.equals(prefix) || uri.startsWith(prefix + "/");
		}

		@Override
		public String getServletPath() {
			String path = super.getServletPath();
			return this.carried && path.startsWith(this.prefix) ? path.substring(this.prefix.length()) : path;
		}

		@Override
		public String getContextPath() {
			return this.prefix + super.getContextPath();
		}

		@Override
		public String getRequestURI() {
			return this.carried ? super.getRequestURI() : this.prefix + super.getRequestURI();
		}

		@Override
		public StringBuffer getRequestURL() {
			String url = super.getRequestURL().toString();
			if (this.carried) {
				return new StringBuffer(url);
			}
			int path = url.indexOf('/', url.indexOf("//") + 2);
			return new StringBuffer(path < 0 ? url + this.prefix
					: url.substring(0, path) + this.prefix + url.substring(path));
		}
	}
}
