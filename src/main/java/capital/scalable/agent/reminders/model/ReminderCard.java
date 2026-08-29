package capital.scalable.agent.reminders.model;

import java.time.LocalDate;
import java.util.Objects;

import capital.scalable.agent.reminders.entity.ReminderEntity;

/**
 * One reminder, at the moment it is owed.
 *
 * <p>Everything the delivery needs in order to be honest about itself. Evaluation decides
 * <em>whether</em> a reminder speaks; this says what it must admit when it does.
 *
 * @param deliveryNumber which delivery this is, counting from one — so a reminder written about a
 *     price two years ago cannot read as a fresh thought
 * @param late true when the tick that should have carried this one did not run. Stated, never
 *     hidden: a card that is silently late reads exactly like a timely one.
 * @param finalDelivery true when this exhausts the limit. Said out loud, because a series that
 *     simply stops appearing cannot be told apart from one that broke.
 * @param movedFrom the reporting date this reminder previously spoke for, when that date was
 *     withdrawn and rewritten rather than having passed. Null in the ordinary case. Without it a
 *     second card for a postponed report is indistinguishable from a duplicate.
 */
public record ReminderCard(
		ReminderEntity reminder,
		LocalDate event,
		int deliveryNumber,
		boolean late,
		boolean finalDelivery,
		LocalDate movedFrom) {

	public boolean wasMoved() {
		return Objects.nonNull(this.movedFrom);
	}
}
