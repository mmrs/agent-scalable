package capital.scalable.agent.console.controller;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderState;

import static org.assertj.core.api.Assertions.assertThat;

/** What the calendar says became of a reminder: never "Sent" for one that was not. */
class ReminderStandingTest {

	private static final LocalDate DAY = LocalDate.of(2026, 12, 22);

	private static ReminderEntity reminder(AnchorKind anchor, int deliveries, LocalDate fired, LocalDate missed,
			ReminderState state) {
		boolean dated = anchor == AnchorKind.AT;
		return new ReminderEntity("r1", "US0378331005", "note", anchor,
				dated ? Instant.parse("2026-12-22T21:00:00Z") : null, dated ? null : 1, LocalTime.of(8, 0),
				dated ? 1 : null, deliveries, fired, missed, state, null, "test", null, null);
	}

	@Test
	@DisplayName("a dated reminder whose window passed unserved was missed, and one delivered was sent")
	void datedOne() {
		assertThat(CalendarController.standing(reminder(AnchorKind.AT, 0, null, DAY, ReminderState.SPENT), DAY))
				.isEqualTo("Missed");
		assertThat(CalendarController.standing(reminder(AnchorKind.AT, 1, DAY, null, ReminderState.SPENT), DAY))
				.isEqualTo("Sent");
	}

	@Test
	@DisplayName("a repeating one is sent for the report it covered and still waits for the next")
	void repeatingOne() {
		ReminderEntity repeating = reminder(AnchorKind.BEFORE_EARNINGS, 1, DAY, null, ReminderState.PENDING);

		assertThat(CalendarController.standing(repeating, DAY)).isEqualTo("Sent");
		assertThat(CalendarController.standing(repeating, DAY.plusMonths(3))).isEqualTo("Will remind you");
	}
}
