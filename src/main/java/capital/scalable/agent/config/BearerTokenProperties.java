package capital.scalable.agent.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The token every request must carry.
 *
 * <p>Loopback binding keeps the server off the network; this keeps it away from every other
 * process on the same machine. Both are required — a local port is not a private one.
 *
 * <p>There is deliberately no default. Supply it out of band, never in a committed file:
 * {@code AGENT_SECURITY_TOKEN=…}. An absent value fails startup, which is the point.
 */
@Validated
@ConfigurationProperties(prefix = "agent.security")
public record BearerTokenProperties(
		@NotBlank(message = "agent.security.token must be set — supply it via AGENT_TOKEN in secret/*.yaml")
		@Size(min = 32, message = "agent.security.token must be at least 32 characters")
		String token) {
}
