package capital.scalable.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Duration;
import java.time.LocalTime;
import java.util.function.Supplier;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * What the user asked to be told, and when it is too late to tell them.
 *
 * <p>Its own prefix rather than a nested record, for the reason {@code agent.earnings} has one:
 * this is a capability with a lifecycle of its own, not a knob on something else.
 */
@Validated
@ConfigurationProperties(prefix = "agent.reminders")
public record ReminderProperties(

		@NotNull(message = "agent.reminders.enabled is required")
		Boolean enabled,

		/**
		 * How long after falling due a reminder may still be delivered.
		 *
		 * <p>Past this it is recorded as missed and nothing is sent — a reminder arriving after the
		 * moment it named reports a miss rather than prompting anything.
		 *
		 * <p>Long enough to survive a slow boot, short enough not to outlast the report itself.
		 */
		@NotNull(message = "agent.reminders.grace is required")
		Duration grace,

		/** When the reminders are checked; {@link #tick()} is the gap between two checks. */
		@NotBlank(message = "agent.reminders.cron is required")
		String cron,

		/** For planning: the trading day before the report, early enough to think about it. */
		@Valid
		@NotNull(message = "agent.reminders.morning-before is required")
		Lead morningBefore,

		/** For acting: the report's own day, while a session is still open. */
		@Valid
		@NotNull(message = "agent.reminders.before-close is required")
		Lead beforeClose) implements Supplier<ReminderProperties> {

	/** A record is its own fixed supplier: a test passes one where a reader takes live settings. */
	@Override
	public ReminderProperties get() {
		return this;
	}

	/** The gap between two checks, read from the cron; past it a due reminder counts as missed. */
	public Duration tick() {
		return CronCadence.of(this.cron);
	}


	/**
	 * A named offset from a reporting date.
	 *
	 * <p>Counted in trading days, so a lead of one from a Monday report is the preceding Friday
	 * rather than a Sunday on which the card would carry Friday's prices anyway.
	 *
	 * @param daysBefore zero means the report's own day
	 */
	public record Lead(

			@NotNull(message = "a reminder lead needs days-before")
			@PositiveOrZero(message = "a reminder lead counts backwards from the report")
			Integer daysBefore,

			@NotNull(message = "a reminder lead needs the time of day it is owed")
			LocalTime at) {
	}
}
