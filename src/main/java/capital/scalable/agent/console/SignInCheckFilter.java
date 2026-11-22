package capital.scalable.agent.console;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Objects;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import capital.scalable.agent.console.service.SignInService;

/**
 * Ends a session whose sign-in has been ended, on its very next request.
 *
 * <p>A session is in memory and a sign-in is in the database; ending one from the profile page
 * removes the sign-in, and this is what makes every session holding it stop working at once. A
 * signed-in session that names no sign-in is treated the same way: it fails closed.
 */
public class SignInCheckFilter extends OncePerRequestFilter {

	static final String ENDED = "/console/login?ended";

	private final SignInService signIns;

	public SignInCheckFilter(SignInService signIns) {
		this.signIns = signIns;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return ConsolePaths.within(request).startsWith("/console/login");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (Objects.isNull(authentication) || authentication instanceof AnonymousAuthenticationToken
				|| !authentication.isAuthenticated()) {
			chain.doFilter(request, response);
			return;
		}
		HttpSession session = request.getSession(false);
		Object series = Objects.isNull(session) ? null : session.getAttribute(ConsoleRememberMeServices.SERIES);
		if (series instanceof String live && this.signIns.isLive(live)) {
			chain.doFilter(request, response);
			return;
		}
		if (Objects.nonNull(session)) {
			session.invalidate();
		}
		SecurityContextHolder.clearContext();
		response.sendRedirect(ConsolePaths.to(request, ENDED));
	}
}
