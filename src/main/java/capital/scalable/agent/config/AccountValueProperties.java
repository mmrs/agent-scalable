package capital.scalable.agent.config;

import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The account's daily value, kept from what each monitor cycle already read: the broker's total
 * and cash, so net contribution and lifetime P/L can be drawn day by day.
 */
@Validated
@ConfigurationProperties(prefix = "agent.account-value")
public record AccountValueProperties(

		@NotNull(message = "agent.account-value.enabled is required")
		Boolean enabled) {
}
