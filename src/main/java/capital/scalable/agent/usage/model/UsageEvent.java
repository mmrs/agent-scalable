package capital.scalable.agent.usage.model;

import java.time.LocalDate;
import java.util.Map;
import java.util.Objects;

/**
 * One outbound call, as it is recorded.
 *
 * @param feature the subcommand or tool being served, so a tally can be attributed
 * @param figures what the call cost beyond happening — tokens and dollars for a model call,
 *     empty for everything else. A call is still counted when the backend cannot say, so an
 *     unpriced answer reads as a call with no figures rather than as no call.
 */
public record UsageEvent(LocalDate day, UsageKind kind, String command, String feature,
		Map<String, Number> figures) {

	public UsageEvent {
		figures = Objects.isNull(figures) ? Map.of() : Map.copyOf(figures);
	}

	public UsageEvent(LocalDate day, UsageKind kind, String command, String feature) {
		this(day, kind, command, feature, Map.of());
	}
}
