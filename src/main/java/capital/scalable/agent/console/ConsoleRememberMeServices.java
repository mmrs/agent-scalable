package capital.scalable.agent.console;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

import lombok.extern.slf4j.Slf4j;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.rememberme.CookieTheftException;
import org.springframework.security.web.authentication.rememberme.InvalidCookieException;
import org.springframework.security.web.authentication.rememberme.PersistentRememberMeToken;
import org.springframework.security.web.authentication.rememberme.PersistentTokenBasedRememberMeServices;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationException;

import capital.scalable.agent.console.service.SignInService;
import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;

/**
 * Keeps a console sign-in across deploys, one remembered sign-in per device.
 *
 * <p>Three changes to Spring's service. A presented token is hashed before it is compared, since
 * only hashes are stored. The live session records which sign-in it belongs to, so ending that
 * sign-in can end the session. Signing out ends this device's sign-in only, not every device's.
 */
@Slf4j
public class ConsoleRememberMeServices extends PersistentTokenBasedRememberMeServices {

	/** The session attribute naming the sign-in a session belongs to. */
	public static final String SERIES = ConsoleRememberMeServices.class.getName() + ".series";

	private final SignInService signIns;

	private final Duration grace;

	private final ActivityService activity;

	public ConsoleRememberMeServices(String key, UserDetailsService users, SignInService signIns,
			Duration grace, ActivityService activity) {
		super(key, users, signIns);
		this.signIns = signIns;
		this.activity = activity;
		this.grace = grace;
		setAlwaysRemember(true);
	}

	/**
	 * A replayed token has already ended every sign-in by the time it is thrown; the visitor is
	 * sent to sign in like any other, rather than shown a server error.
	 */
	@Override
	public Authentication autoLogin(HttpServletRequest request, HttpServletResponse response) {
		try {
			return super.autoLogin(request, response);
		}
		catch (CookieTheftException ex) {
			log.warn("A replayed console sign-in token ended every sign-in");
			this.activity.record(Kind.REPLAYED_TOKEN, "A replaced sign-in token was presented again, "
					+ "so every device was signed out", "system");
			return null;
		}
	}

	/**
	 * A code sign-in names the device, and replaces the sign-in this browser already carried: the
	 * same browser signing in again is one device, not two.
	 */
	@Override
	protected void onLoginSuccess(HttpServletRequest request, HttpServletResponse response,
			Authentication authentication) {
		String previous = carriedSeries(request);
		super.onLoginSuccess(request, response, authentication);
		HttpSession session = request.getSession(false);
		if (Objects.nonNull(session) && session.getAttribute(SERIES) instanceof String series) {
			String device = SignInService.deviceOf(request.getHeader("User-Agent"));
			this.signIns.name(series, device);
			this.activity.record(Kind.SIGNED_IN, "Signed in on " + device, "you");
			if (Objects.nonNull(previous) && !previous.equals(series)) {
				this.signIns.end(authentication.getName(), previous);
			}
		}
	}

	/** The series in the remember-me cookie this browser sent, or null; never trusted beyond ending. */
	private String carriedSeries(HttpServletRequest request) {
		String cookie = extractRememberMeCookie(request);
		if (Objects.isNull(cookie) || cookie.isEmpty()) {
			return null;
		}
		try {
			String[] tokens = decodeCookie(cookie);
			return tokens.length == 2 ? tokens[0] : null;
		}
		catch (InvalidCookieException ex) {
			return null;
		}
	}

	@Override
	protected UserDetails processAutoLoginCookie(String[] cookieTokens, HttpServletRequest request,
			HttpServletResponse response) {
		if (cookieTokens.length != 2) {
			throw new InvalidCookieException("Cookie token did not contain 2 tokens");
		}
		String series = cookieTokens[0];
		String presented = SignInService.hash(cookieTokens[1]);
		PersistentRememberMeToken token = this.signIns.getTokenForSeries(series);
		if (Objects.isNull(token)) {
			throw new RememberMeAuthenticationException("No live sign-in for this cookie");
		}
		if (!presented.equals(token.getTokenValue())) {
			// A request that left before the last rotation carries the token it replaced. Within
			// the grace it is let through unrotated: the browser already holds the new one.
			Optional<String> crossed = this.signIns.justRotated(series, presented, this.grace);
			if (crossed.isPresent()) {
				request.getSession().setAttribute(SERIES, series);
				return getUserDetailsService().loadUserByUsername(crossed.get());
			}
			String device = this.signIns.device(series).orElse("an unnamed device");
			Optional<Duration> ago = this.signIns.replacedAgo(series, presented);
			log.warn("Console sign-in {} on {} presented a replaced token ({}) for {}", tag(series), device,
					ago.map(each -> "the last one, replaced " + each.toSeconds() + " s ago")
							.orElse("older than the last one"), described(request));
			if (ago.isPresent()) {
				// What a browser that lost the last renewal's cookie sends. The same kind of
				// device is renewed; another kind is signed out, and an older token is theft.
				if (SignInService.deviceOf(request.getHeader("User-Agent")).equals(device)) {
					return recovered(request, response, series, presented, token);
				}
				this.signIns.end(token.getUsername(), series);
				this.activity.record(Kind.REPLAYED_TOKEN, "A replaced sign-in token was presented again "
						+ "from another kind of device than " + device + ", so that device was signed out",
						"system");
				throw new RememberMeAuthenticationException("The last replaced token was presented again");
			}
			this.signIns.removeUserTokens(token.getUsername());
			throw new CookieTheftException("A console sign-in token was presented after it was replaced");
		}
		// Rotated only if still the presented token: of two requests carrying it, one rotates and
		// sets the cookie, the other leaves the winner's cookie in place rather than overwrite it.
		String next = generateTokenData();
		boolean rotated;
		try {
			rotated = this.signIns.rotate(series, presented, next);
		}
		catch (RuntimeException ex) {
			// The write may have landed though its answer did not. This sign-in ends, so no token
			// is left to read later as stolen, and the device signs in again; Spring drops the cookie.
			try {
				this.signIns.end(token.getUsername(), series);
			}
			catch (RuntimeException ignored) {
				// Out with the database too; it expires by itself.
			}
			throw new RememberMeAuthenticationException("The sign-in could not be renewed");
		}
		if (rotated) {
			log.info("Console sign-in {} on {} renewed by {}", tag(series),
					this.signIns.device(series).orElse("an unnamed device"), described(request));
			setCookie(new String[] { series, next }, getTokenValiditySeconds(), request, response);
		}
		else {
			request.getSession().setAttribute(SERIES, series);
		}
		return getUserDetailsService().loadUserByUsername(token.getUsername());
	}

	/** Renews a sign-in whose browser lost the last renewal's cookie, and lets the request through. */
	private UserDetails recovered(HttpServletRequest request, HttpServletResponse response, String series,
			String presented, PersistentRememberMeToken token) {
		String next = generateTokenData();
		boolean recovered;
		try {
			recovered = this.signIns.recover(series, presented, token.getTokenValue(), next);
		}
		catch (RuntimeException ex) {
			throw new RememberMeAuthenticationException("The sign-in could not be renewed");
		}
		if (recovered) {
			log.info("Console sign-in {} on {} renewed again after the browser lost the last cookie, by {}",
					tag(series), this.signIns.device(series).orElse("an unnamed device"), described(request));
			setCookie(new String[] { series, next }, getTokenValiditySeconds(), request, response);
		}
		else {
			request.getSession().setAttribute(SERIES, series);
		}
		return getUserDetailsService().loadUserByUsername(token.getUsername());
	}

	/** A short handle for one sign-in in the log, not its series. */
	private static String tag(String series) {
		return SignInService.hash(series).substring(0, 8);
	}

	/** The request's method, path and kind, never its parameters. */
	private static String described(HttpServletRequest request) {
		return request.getMethod() + " " + request.getRequestURI() + " ("
				+ Objects.requireNonNullElse(request.getHeader("Sec-Fetch-Dest"), "?") + ")";
	}

	@Override
	protected void setCookie(String[] tokens, int maxAge, HttpServletRequest request,
			HttpServletResponse response) {
		super.setCookie(tokens, maxAge, request, response);
		request.getSession().setAttribute(SERIES, tokens[0]);
	}

	@Override
	public void logout(HttpServletRequest request, HttpServletResponse response,
			Authentication authentication) {
		cancelCookie(request, response);
		HttpSession session = request.getSession(false);
		if (Objects.nonNull(session) && Objects.nonNull(authentication)
				&& session.getAttribute(SERIES) instanceof String series) {
			String device = this.signIns.device(series).orElse("this device");
			this.signIns.end(authentication.getName(), series);
			this.activity.record(Kind.SIGNED_OUT, "Signed out on " + device, "you");
		}
	}
}
