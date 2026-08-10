package capital.scalable.agent.config;

import java.util.List;

import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Which rule-driven alert kinds reach which channel.
 *
 * <p>The retired system's per-channel {@code kinds} lists, restored: a kind reaches a channel
 * only if named for it, so the two channels can differ — BUY-only banners on the desktop while
 * the phone receives everything, or the reverse. An empty list is a deliberately silent channel,
 * which is why both lists are required rather than defaulted: a channel that fell quiet by
 * omission would be indistinguishable from one that was configured to be.
 */
@Validated
@ConfigurationProperties(prefix = "agent.alerts")
public record AlertsProperties(

		@NotNull(message = "agent.alerts.desktop-kinds is required")
		List<AlertKind> desktopKinds,

		@NotNull(message = "agent.alerts.telegram-kinds is required")
		List<AlertKind> telegramKinds) {
}
