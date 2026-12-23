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

	/** How many firings from the reference Monday are compared: more than a week of a per-second cron. */
	private static final int SHORTEST_WINDOW = 5000;

	/**
	 * The closest two consecutive firings come over the first {@value #SHORTEST_WINDOW} from a
	 * reference Monday, or null for a cron that never fires. An uneven cron such as {@code 0,5 * * * * *}
	 * has a short gap {@link #of} would not show.
	 */
	public static Duration shortest(String cron) {
		if (Objects.isNull(cron) || !CronExpression.isValidExpression(cron)) {
			return null;
		}
		CronExpression expression = CronExpression.parse(cron);
		LocalDateTime previous = expression.next(FROM);
		Duration shortest = null;
		for (int i = 0; i < SHORTEST_WINDOW && Objects.nonNull(previous); i++) {
			LocalDateTime next = expression.next(previous);
			if (Objects.isNull(next)) {
				break;
			}
			Duration gap = Duration.between(previous, next);
			shortest = Objects.isNull(shortest) || gap.compareTo(shortest) < 0 ? gap : shortest;
			previous = next;
		}
		return shortest;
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
