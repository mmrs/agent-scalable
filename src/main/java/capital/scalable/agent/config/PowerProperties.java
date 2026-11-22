package capital.scalable.agent.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * When to say the host has lost main power.
 *
 * <p>Required rather than defaulted, like every other window here: an alert that never fires
 * because a key was missing looks exactly like a machine that never lost power.
 *
 * <p>{@code agent.power.enabled} is deliberately not bound. It gates the bean through
 * {@code @ConditionalOnProperty}, the same way {@code agent.monitor.enabled} does, and a copy
 * here would be a second reading of one switch.
 */
@Validated
@ConfigurationProperties(prefix = "agent.power")
public record PowerProperties(

		/**
		 * Read by the {@code @Scheduled} annotation from the placeholder, not from here. Bound
		 * anyway so a malformed value fails the context naming the key, rather than the scheduler.
		 */
		@NotNull(message = "agent.power.poll is required")
		Duration poll,

		@NotNull(message = "agent.power.alert-after is required")
		Duration alertAfter,

		@NotNull(message = "agent.power.read-timeout is required")
		Duration readTimeout,

		/**
		 * The host's own grace period before it powers off, quoted by the warning.
		 *
		 * <p>Kept in step with the host by hand — nothing here reads the rule that acts, so the
		 * two can disagree and only the message would show it. Zero names no deadline at all,
		 * which is the honest setting for a host with no such rule.
		 */
		@NotNull(message = "agent.power.shutdown-after is required (0s for none)")
		Duration shutdownAfter) implements Supplier<PowerProperties> {

	@Override
	public PowerProperties get() {
		return this;
	}


	/**
	 * The warning must go out before the host powers off; once this was a build test over the
	 * seed, but the console and mongosh can now set either value, so the binding checks it.
	 */
	@AssertTrue(message = "agent.power.alert-after must be shorter than agent.power.shutdown-after, "
			+ "or the warning comes after the machine is off")
	public boolean isAlertBeforeShutdown() {
		return Objects.isNull(this.alertAfter) || Objects.isNull(this.shutdownAfter)
				|| this.shutdownAfter.isZero() || this.alertAfter.compareTo(this.shutdownAfter) < 0;
	}
}
