package capital.scalable.agent.config;

import jakarta.validation.constraints.NotNull;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Which rule-driven alert kinds reach which channel.
 *
 * <p>The retired system's per-channel {@code kinds} lists, restored: a kind reaches a channel only if
 * named for it, so BUY-only banners can go to the desktop while the phone receives everything. Both
 * lists are required rather than defaulted — a channel silent by omission must not look configured.
 */
@Validated
@ConfigurationProperties(prefix = "agent.alerts")
public record AlertsProperties(

		@NotNull(message = "agent.alerts.desktop-kinds is required")
		List<AlertKind> desktopKinds,

		@NotNull(message = "agent.alerts.telegram-kinds is required")
		List<AlertKind> telegramKinds,

		/** The browsers that turned notifications on in the console; prices and percentages, no share count or euro P/L. */
		@NotNull(message = "agent.alerts.browser-kinds is required")
		List<AlertKind> browserKinds) {
}
