package capital.scalable.agent.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.function.Supplier;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * When to remind the user that the broker session is about to end.
 *
 * <p>Required rather than defaulted, as {@link PowerProperties} is: a reminder that never fires
 * because a key was missing looks exactly like a session that never ends.
 */
@Validated
@ConfigurationProperties(prefix = "agent.broker.session-expiry")
public record SessionExpiryProperties(

		/** How long a sign-in lasts. Configured, because `sc` reports it nowhere. */
		@NotNull(message = "agent.broker.session-expiry.lifetime is required")
		Duration lifetime,

		/** How long before the estimated end the reminder goes out. */
		@NotNull(message = "agent.broker.session-expiry.remind-before is required")
		Duration remindBefore,

		/**
		 * Read by the {@code @Scheduled} annotation from the placeholder. Bound anyway so a
		 * missing value fails the context naming the key. "-" turns the timer off.
		 */
		@NotBlank(message = "agent.broker.session-expiry.cron is required")
		String cron) implements Supplier<SessionExpiryProperties> {

	@Override
	public SessionExpiryProperties get() {
		return this;
	}

}
