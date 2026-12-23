package capital.scalable.agent.ingest.service;

import capital.scalable.agent.jobs.Switchable;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import java.util.function.Supplier;

import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.TriggerContext;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;

/**
 * A cron that is read again before every firing, so a changed cadence applies from the next one
 * and no restart. A cron that is {@code "-"} or does not parse never fires, and is looked at again
 * a minute later, so setting it back switches the job on without a restart either.
 */
public final class LiveCronTrigger implements Trigger, Switchable {

	/** How long a switched-off job waits before its cron is read again. */
	static final long RECHECK_SECONDS = 60;

	private final String key;

	private final Supplier<String> cron;

	private final ZoneId zone;

	public LiveCronTrigger(String key, Supplier<String> cron, ZoneId zone) {
		this.key = key;
		this.cron = cron;
		this.zone = zone;
	}

	/** Whether the cadence currently asks for runs. */
	@Override
	public boolean enabled() {
		return usable(this.cron.get());
	}

	private static boolean usable(String expression) {
		return Objects.nonNull(expression) && CronExpression.isValidExpression(expression);
	}

	@Override
	public Instant nextExecution(TriggerContext context) {
		// Read once: a second read could see a changed, unusable value, and a trigger that throws
		// or answers null ends its job for good.
		String expression = this.cron.get();
		Instant next = usable(expression)
				? new CronTrigger(expression, this.zone).nextExecution(context) : null;
		return Objects.requireNonNullElseGet(next,
				() -> context.getClock().instant().plusSeconds(RECHECK_SECONDS));
	}

	@Override
	public String toString() {
		return "live " + this.key + " = " + this.cron.get();
	}
}
