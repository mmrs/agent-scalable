package capital.scalable.agent.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;

/**
 * Browser notifications: the VAPID key pair that signs each request to a push service, and how long
 * a message waits for a browser that is offline.
 *
 * <p>Protected, so only {@code application.yaml} sets it; the keys come from {@code secret/*.yaml}.
 * Without both keys and a subject the channel is off and the profile page says so.
 */
@Validated
@ConfigurationProperties(prefix = "agent.push")
public record PushProperties(

		/** Uncompressed P-256 public key, base64url: what a browser subscribes against. */
		String publicKey,

		/** The matching 32-byte private scalar, base64url. */
		String privateKey,

		/** Who the push service may contact about this sender: a mailto: or https: URL. */
		String subject,

		/** How long a push service holds a message for a browser that is not running. */
		@NotNull(message = "agent.push.ttl is required")
		Duration ttl,

		/** How long one request to a push service may take. */
		@NotNull(message = "agent.push.timeout is required")
		Duration timeout) {

	public boolean isConfigured() {
		return StringUtils.hasText(this.publicKey) && StringUtils.hasText(this.privateKey)
				&& StringUtils.hasText(this.subject);
	}
}
