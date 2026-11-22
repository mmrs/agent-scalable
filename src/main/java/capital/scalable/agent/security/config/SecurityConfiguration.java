package capital.scalable.agent.security.config;

import java.io.IOException;
import java.util.Objects;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import jakarta.servlet.DispatcherType;

import capital.scalable.agent.config.BearerTokenProperties;
import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.console.ConsolePaths;
import capital.scalable.agent.console.ConsoleRememberMeServices;
import capital.scalable.agent.console.LoginCodeSentHandler;
import capital.scalable.agent.console.SignInCheckFilter;
import capital.scalable.agent.console.service.SignInService;
import capital.scalable.agent.console.LoginRateLimitFilter;
import capital.scalable.agent.console.service.LoginCodeService;
import capital.scalable.agent.console.service.LoginRateLimitService;
import capital.scalable.agent.security.BearerTokenFilter;
import capital.scalable.agent.security.LoopbackOnlyGuard;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.ott.OneTimeTokenAuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.ott.DefaultGenerateOneTimeTokenRequestResolver;
import org.springframework.security.web.authentication.ott.GenerateOneTimeTokenFilter;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationFilter;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;
import jakarta.servlet.http.HttpServletRequest;

/**
 * One chain per port, and each port answers only its own paths.
 *
 * <p>MCP: {@link LoopbackOnlyGuard} keeps the server off the network, and the bearer token keeps
 * it away from every other process on this machine — a local port is not a private one.
 *
 * <p>Console: signed in by a one-time code, and whatever else it requires, it can never reach
 * {@code /mcp}, whatever token comes with the request.
 */
@Configuration
public class SecurityConfiguration {

	static final String LOGIN = "/console/login";

	/**
	 * What a console page, or a report inside it, may load and where its forms may post. Inline
	 * script and style stay allowed because the pages carry their own; the weight is in the rest:
	 * nothing posts off this origin, nothing frames it, and only Google Fonts loads from outside.
	 */
	static final String CONSOLE_CSP = "default-src 'self'; script-src 'self' 'unsafe-inline'; "
			+ "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; "
			+ "font-src 'self' https://fonts.gstatic.com; img-src 'self' data: https:; "
			+ "connect-src 'self'; frame-ancestors 'self'; form-action 'self'; base-uri 'self'; "
			+ "object-src 'none'";

	/**
	 * Relative, so the redirect is built from nothing the request says about itself: an absolute one
	 * took its host from the Host header and its port from X-Forwarded-Port.
	 */
	private static final LoginUrlAuthenticationEntryPoint SIGN_IN = relative(
			new LoginUrlAuthenticationEntryPoint(LOGIN));

	private static LoginUrlAuthenticationEntryPoint relative(LoginUrlAuthenticationEntryPoint entry) {
		entry.setFavorRelativeUris(true);
		return entry;
	}

	private static final Http403ForbiddenEntryPoint REFUSE = new Http403ForbiddenEntryPoint();

	@Bean
	@Order(1)
	SecurityFilterChain consoleChain(HttpSecurity http, ConsoleProperties console,
			LoginCodeService codes, LoginCodeSentHandler sent, LoginRateLimitService limits,
			OneTimeTokenAuthenticationProvider provider, ConsoleRememberMeServices remembered,
			SignInService signIns) throws Exception {
		int port = console.port();
		DefaultGenerateOneTimeTokenRequestResolver resolver = new DefaultGenerateOneTimeTokenRequestResolver();
		resolver.setExpiresIn(console.login().codeTtl());
		return http
				.securityMatcher(request -> request.getLocalPort() == port)
				.authorizeHttpRequests(requests -> requests
						.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
						.requestMatchers(LOGIN, LOGIN + "/**").permitAll()
						// The notification service worker, the install manifest and its icons: static, and
						// fetched by the browser itself, without the session.
						.requestMatchers(HttpMethod.GET, "/console/sw.js", "/console/manifest.webmanifest",
								"/console/icon-180.png", "/console/icon-192.png", "/console/icon-512.png")
						.permitAll()
						.requestMatchers("/", "/console/**").hasRole("CONSOLE")
						.anyRequest().denyAll())
				.oneTimeTokenLogin(ott -> ott
						.tokenService(codes)
						.authenticationProvider(provider)
						.generateRequestResolver(resolver)
						.tokenGeneratingUrl(LOGIN + "/send")
						.tokenGenerationSuccessHandler(sent)
						.loginProcessingUrl(LOGIN + "/verify")
						.loginPage(LOGIN)
						.showDefaultSubmitPage(false)
						.defaultSuccessUrl("/console/reports")
						.failureHandler(new SimpleUrlAuthenticationFailureHandler(LOGIN + "/code?error")))
				// The token is made before the page renders, not when the form inside it does: by then
				// a long page has filled the response buffer and the session can no longer be created.
				.csrf(csrf -> csrf.csrfTokenRequestHandler(eagerCsrf()))
				// The reports page frames the archive; only a console page may frame a console page.
				.headers(headers -> headers.frameOptions(frame -> frame.sameOrigin())
						.referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.SAME_ORIGIN))
						.contentSecurityPolicy(csp -> csp.policyDirectives(CONSOLE_CSP)))
				.rememberMe(remember -> remember
						.rememberMeServices(remembered)
						.key(remembered.getKey()))
				.logout(logout -> logout
						.logoutUrl("/console/logout")
						.logoutSuccessUrl(LOGIN + "?signedout"))
				// A console page sends the visitor to sign in; anything else on this port, /mcp
				// included, is simply refused.
				.exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(
						(request, response, denied) -> {
							if (isConsolePage(request)) {
								SIGN_IN.commence(request, response, denied);
							}
							else {
								REFUSE.commence(request, response, denied);
							}
						})
						.accessDeniedHandler(SecurityConfiguration::denied))
				.addFilterBefore(new LoginRateLimitFilter(limits), GenerateOneTimeTokenFilter.class)
				.addFilterAfter(new SignInCheckFilter(signIns), RememberMeAuthenticationFilter.class)
				.build();
	}

	private static final AccessDeniedHandler REFUSED = new AccessDeniedHandlerImpl();

	/**
	 * A console form from before a restart or a sign-out carries a token the server no longer knows.
	 * That is an expired page, not an attack worth a bare 403: send the visitor back to where the form
	 * lives, told to try again. A request with no token at all is no form of ours, and is refused.
	 */
	static void denied(HttpServletRequest request, HttpServletResponse response,
			AccessDeniedException denied) throws IOException, ServletException {
		if (!(denied instanceof CsrfException) || !isConsolePage(request)
				|| Objects.isNull(request.getParameter("_csrf"))) {
			REFUSED.handle(request, response, denied);
			return;
		}
		String path = ConsolePaths.within(request);
		String back = path.startsWith("/console/settings") ? "/console/settings"
				: path.startsWith("/console/profile") || path.startsWith("/console/push")
						? "/console/profile"
				: path.startsWith(LOGIN) || path.equals("/console/logout") ? LOGIN
				: "/console/reports";
		response.sendRedirect(ConsolePaths.to(request, back + "?expired"));
	}

	private static XorCsrfTokenRequestAttributeHandler eagerCsrf() {
		XorCsrfTokenRequestAttributeHandler handler = new XorCsrfTokenRequestAttributeHandler();
		handler.setCsrfRequestAttributeName(null);
		return handler;
	}

	static boolean isConsolePage(HttpServletRequest request) {
		String path = ConsolePaths.within(request);
		return "/".equals(path) || "/console".equals(path) || path.startsWith("/console/");
	}

	@Bean
	@Order(2)
	SecurityFilterChain mcpChain(HttpSecurity http, BearerTokenProperties properties)
			throws Exception {
		return http
				// No browser reaches this port, so there is no session to fix and no form to
				// forge. Disabling both removes machinery that would otherwise be misread as
				// protection this design does not rely on.
				.csrf(csrf -> csrf.disable())
				.sessionManagement(Customizer.withDefaults())
				.authorizeHttpRequests(requests -> requests
						// The MCP stream is answered on an async dispatch, and a failure on an
						// error dispatch; both are the request the token already admitted.
						.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
						.requestMatchers("/mcp", "/mcp/**").permitAll()
						.anyRequest().denyAll())
				.addFilterBefore(new BearerTokenFilter(properties.token()),
						UsernamePasswordAuthenticationFilter.class)
				.build();
	}
}
