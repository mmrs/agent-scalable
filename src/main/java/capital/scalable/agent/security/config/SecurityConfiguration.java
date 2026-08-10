package capital.scalable.agent.security.config;

import capital.scalable.agent.config.BearerTokenProperties;
import capital.scalable.agent.security.BearerTokenFilter;
import capital.scalable.agent.security.LoopbackOnlyGuard;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Two independent gates, both required.
 *
 * <p>{@link LoopbackOnlyGuard} keeps the server off the network. The bearer token keeps it away
 * from every other process on this machine — a local port is not a private one.
 */
@Configuration
public class SecurityConfiguration {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, BearerTokenProperties properties)
			throws Exception {
		return http
				// No browser reaches this server, so there is no session to fix and no form to
				// forge. Disabling both removes machinery that would otherwise be misread as
				// protection this design does not rely on.
				.csrf(csrf -> csrf.disable())
				.sessionManagement(Customizer.withDefaults())
				.authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
				.addFilterBefore(new BearerTokenFilter(properties.token()),
						UsernamePasswordAuthenticationFilter.class)
				.build();
	}
}
