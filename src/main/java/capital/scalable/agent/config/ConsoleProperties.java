package capital.scalable.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The console: the browser-facing part, on its own loopback port beside MCP's.
 *
 * <p>The address is checked by {@code LoopbackOnlyGuard} as well as here: Funnel is what reaches it
 * from outside, and a console bound anywhere else would be reachable without passing through it.
 */
@Validated
@ConfigurationProperties(prefix = "agent.console")
public record ConsoleProperties(

		@NotBlank(message = "agent.console.address is required")
		String address,

		@NotNull(message = "agent.console.port is required")
		@Min(value = 1, message = "agent.console.port must be a port number")
		@Max(value = 65535, message = "agent.console.port must be a port number")
		Integer port,

		/**
		 * Where the console is reached from outside, for links in sign-in emails. Configured, never
		 * taken from the request: a forged Host header would otherwise put an attacker's host in a
		 * link carrying the user's code. Empty sends the code without a link.
		 */
		@NotNull(message = "agent.console.public-url is required (empty for no links)")
		String publicUrl,


		@NotNull(message = "agent.console.login is required")
		@Valid
		Login login,

		@NotNull(message = "agent.console.events is required")
		@Valid
		Events events) {

	/** The lines open pages listen on for what was just stored. */
	public record Events(

			/** How often a quiet line says it is alive; a page that hears nothing for longer reconnects. */
			@NotNull(message = "agent.console.events.heartbeat is required")
			Duration heartbeat,

			/** How long one line lasts before the page opens the next, which checks the sign-in anew. */
			@NotNull(message = "agent.console.events.lifetime is required")
			Duration lifetime,

			/** Lines open at once; a page past it reads on its own clock instead. */
			@NotNull(message = "agent.console.events.max-connections is required")
			@Min(value = 1, message = "agent.console.events.max-connections must be at least 1")
			Integer maxConnections) {
	}

	/** Passwordless sign-in. Every limit here is enforced server-side. */
	public record Login(

			/** The one address that may sign in; blank refuses every sign-in. */
			@NotNull(message = "agent.console.login.email is required (empty refuses sign-in)")
			String email,

			@NotNull(message = "agent.console.login.code-ttl is required")
			Duration codeTtl,

			@NotNull(message = "agent.console.login.attempts-per-code is required")
			@Min(value = 1, message = "agent.console.login.attempts-per-code must be at least 1")
			Integer attemptsPerCode,

			@NotNull(message = "agent.console.login.codes-per-hour is required")
			@Min(value = 1, message = "agent.console.login.codes-per-hour must be at least 1")
			Integer codesPerHour,

			@NotNull(message = "agent.console.login.requests-per-window is required")
			@Min(value = 1, message = "agent.console.login.requests-per-window must be at least 1")
			Integer requestsPerWindow,

			@NotNull(message = "agent.console.login.window is required")
			Duration window,

			/** How long a device stays signed in, however often it is used. */
			@NotNull(message = "agent.console.login.remember-for is required")
			Duration rememberFor,

			/**
			 * How long the token a device presented before its last rotation still counts. Two
			 * requests in flight together would otherwise read as a stolen token and end every
			 * sign-in; a replay later than this still does.
			 */
			@NotNull(message = "agent.console.login.rotation-grace is required")
			Duration rotationGrace,

			/**
			 * How long a sign-in's live check is trusted before the database is asked again. Ends
			 * made here apply at once; this bounds one made by hand in the database.
			 */
			@NotNull(message = "agent.console.login.sign-in-recheck is required")
			Duration signInRecheck,

			/** How many clients, and users' settings codes, the limits remember; past it the oldest goes. */
			@NotNull(message = "agent.console.login.tracked-clients is required")
			@Min(value = 1, message = "agent.console.login.tracked-clients must be at least 1")
			Integer trackedClients,

			/** Settings codes one signed-in user may be sent per rolling hour; sign-in has its own cap. */
			@NotNull(message = "agent.console.login.settings-codes-per-hour is required")
			@Min(value = 1, message = "agent.console.login.settings-codes-per-hour must be at least 1")
			Integer settingsCodesPerHour,

			/**
			 * Sign-in codes per rolling day, so guessing is bounded over days too: codes-per-hour
			 * alone lets anyone who knows the address try again every hour, indefinitely.
			 */
			@NotNull(message = "agent.console.login.codes-per-day is required")
			@Min(value = 1, message = "agent.console.login.codes-per-day must be at least 1")
			Integer codesPerDay) {

		/** Whether anyone can sign in at all. */
		public boolean enabled() {
			return !this.email.isBlank();
		}
	}
}
