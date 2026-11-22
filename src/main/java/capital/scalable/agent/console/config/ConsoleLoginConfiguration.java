package capital.scalable.agent.console.config;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.authentication.ott.OneTimeTokenAuthenticationProvider;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.console.ConsoleCodeSender;
import capital.scalable.agent.console.ConsolePaths;
import capital.scalable.agent.console.ConsoleRememberMeServices;
import capital.scalable.agent.console.LoginCodeSentHandler;
import capital.scalable.agent.console.repository.SignInRepository;
import capital.scalable.agent.console.service.SignInService;
import capital.scalable.agent.console.repository.LoginCodeRepository;
import capital.scalable.agent.console.service.LoginCodeDeliveryService;
import capital.scalable.agent.console.service.LoginCodeService;
import capital.scalable.agent.console.service.LoginRateLimitService;

/**
 * The console's passwordless sign-in: codes, their delivery and their limits.
 *
 * <p>The user lookup is built here and handed to the provider, not published as a
 * {@code UserDetailsService} bean, so nothing else in the context can authenticate against it.
 */
@Configuration
public class ConsoleLoginConfiguration {

	static final String ROLE = "ROLE_CONSOLE";

	@Bean
	LoginRateLimitService loginRateLimitService(ConsoleProperties properties, Clock clock) {
		return new LoginRateLimitService(properties.login(), clock);
	}

	@Bean
	LoginCodeService loginCodeService(ConsoleProperties properties, LoginCodeRepository codes,
			LoginRateLimitService limits, Clock clock, ConsoleCodeSender sender) {
		LoginCodeService service = new LoginCodeService(properties.login(), codes, limits, clock);
		// The same single thread that then sends it, so a code is stored before it can arrive.
		service.writeWith(sender::submit);
		return service;
	}

	@Bean
	LoginCodeDeliveryService loginCodeDeliveryService(ObjectProvider<JavaMailSender> mail,
			@Value("${spring.mail.username:}") String sender, AlertDeliveryService telegram,
			ConsoleProperties properties, @Value("${spring.application.name:}") String name) {
		// The link in an email lands under the app's name, as every other console link does.
		String publicUrl = properties.publicUrl().isBlank() ? ""
				: properties.publicUrl().replaceAll("/+$", "") + ConsolePaths.prefixFor(name);
		return new LoginCodeDeliveryService(mail, sender, telegram, publicUrl);
	}

	@Bean
	LoginCodeSentHandler loginCodeSentHandler(LoginCodeDeliveryService delivery,
			ConsoleProperties properties, ConsoleCodeSender sender, LoginCodeService codes,
			LoginRateLimitService limits, ActivityService activity) {
		return new LoginCodeSentHandler(delivery, properties.login().codeTtl(), sender, codes, limits,
				activity);
	}

	@Bean
	ConsoleCodeSender consoleCodeSender() {
		return new ConsoleCodeSender();
	}

	@Bean
	SignInService signInService(SignInRepository signIns, ConsoleProperties properties, Clock clock) {
		return new SignInService(signIns, properties.login().rememberFor(),
				properties.login().signInRecheck(), clock);
	}

	/**
	 * Keyed afresh at every start: the key only binds a remember-me authentication to this
	 * process, and every sign-in it trusts is checked against the database anyway.
	 */
	@Bean
	ConsoleRememberMeServices consoleRememberMeServices(LoginCodeService codes,
			SignInService signIns, ConsoleProperties properties, ActivityService activity,
			@Value("${server.servlet.session.cookie.name}") String sessionCookie,
			@Value("${server.servlet.session.cookie.secure}") boolean secure) {
		ConsoleRememberMeServices services = new ConsoleRememberMeServices(
				UUID.randomUUID().toString(), consoleUser(codes), signIns,
				properties.login().rotationGrace(), activity);
		services.setCookieName(sessionCookie + "-remember");
		services.setUseSecureCookie(secure);
		services.setTokenValiditySeconds(
				Math.toIntExact(properties.login().rememberFor().toSeconds()));
		// Path "/" whatever the published prefix: a __Host- cookie is refused on any other path.
		services.setCookieCustomizer(cookie -> {
			cookie.setAttribute("SameSite", "Lax");
			cookie.setPath("/");
		});
		return services;
	}

	@Bean
	OneTimeTokenAuthenticationProvider consoleAuthenticationProvider(LoginCodeService codes) {
		return new OneTimeTokenAuthenticationProvider(codes, consoleUser(codes));
	}

	/** The one configured address, or nobody. */
	static UserDetailsService consoleUser(LoginCodeService codes) {
		return username -> codes.allowed()
				.filter(allowed -> allowed.equals(username))
				.map(allowed -> User.withUsername(allowed)
						.password("{noop}")
						.authorities(List.of(new SimpleGrantedAuthority(ROLE)))
						.build())
				.orElseThrow(() -> new UsernameNotFoundException("not the console user"));
	}
}
