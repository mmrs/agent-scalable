package capital.scalable.agent.console;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Objects;

import org.springframework.http.HttpMethod;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import capital.scalable.agent.console.service.LoginRateLimitService;

/**
 * Counts every sign-in POST against its client, before a code is issued or checked.
 *
 * <p>The client is the TCP peer, except when the peer is this machine: then it is Funnel's proxy,
 * and the visitor is the last {@code X-Forwarded-For} entry, the one the proxy appended. Entries a
 * caller sent itself sit before it and are ignored.
 */
public class LoginRateLimitFilter extends OncePerRequestFilter {

	static final String LOGIN_PATHS = "/console/login/";

	static final String LIMITED = "/console/login?wait";

	private final LoginRateLimitService limits;

	public LoginRateLimitFilter(LoginRateLimitService limits) {
		this.limits = limits;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !HttpMethod.POST.matches(request.getMethod())
				|| !ConsolePaths.within(request).startsWith(LOGIN_PATHS);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		if (!this.limits.tryRequest(client(request))) {
			response.sendRedirect(ConsolePaths.to(request, LIMITED));
			return;
		}
		chain.doFilter(request, response);
	}

	static String client(HttpServletRequest request) {
		String peer = Objects.toString(request.getRemoteAddr(), "");
		String forwarded = request.getHeader("X-Forwarded-For");
		if (!isLoopback(peer) || !StringUtils.hasText(forwarded)) {
			return peer;
		}
		String[] hops = forwarded.split(",");
		return hops[hops.length - 1].strip();
	}

	private static boolean isLoopback(String address) {
		try {
			return !address.isEmpty() && InetAddress.getByName(address).isLoopbackAddress();
		}
		catch (UnknownHostException ex) {
			return false;
		}
	}
}
