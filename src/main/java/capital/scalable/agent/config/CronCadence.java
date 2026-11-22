package capital.scalable.agent.config;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Objects;

import org.springframework.scheduling.support.CronExpression;

/**
 * How often a cron fires, for the code that reasons about a cadence: the gap between its first
 * two firings after a fixed Monday midnight. One setting, so a duration beside it cannot disagree.
 */
public final class CronCadence {

	/** A Monday at midnight: a weekday cron's first gap from here is its daytime gap. */
	private static final LocalDateTime FROM = LocalDateTime.of(2026, 1, 5, 0, 0);

	private CronCadence() {
	}

	/** Zero for a switched-off ("-") or unparseable cron, which never fires. */
	public static Duration of(String cron) {
		if (Objects.isNull(cron) || !CronExpression.isValidExpression(cron)) {
			return Duration.ZERO;
		}
		CronExpression expression = CronExpression.parse(cron);
		LocalDateTime first = expression.next(FROM);
		LocalDateTime second = Objects.isNull(first) ? null : expression.next(first);
		return Objects.isNull(second) ? Duration.ZERO : Duration.between(first, second);
	}
}
