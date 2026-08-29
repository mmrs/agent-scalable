package capital.scalable.agent.reminders.entity;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Objects;

import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderState;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One thing the user asked to be told, and when.
 *
 * <p>The row holds an anchor, never a due time. A reporting date moves — the sweep withdraws and
 * rewrites projections as they shift — so a stored timestamp would go quietly wrong while the
 * anchor follows the date for nothing. Resolution happens at every evaluation.
 *
 * <p>No TTL, ever. A reminder that expired on its own would stop reminding, which from the outside
 * is indistinguishable from the feature being broken.
 *
 * @param limit how many deliveries this reminder may make, or null for unbounded. This alone
 *     decides recurrence: one is spent after a single delivery, N stops after N. A separate repeat
 *     flag beside it could contradict it, and something would then have to decide which wins.
 * @param lastFiredFor the reporting date this reminder last spoke for, so a second card for the
 *     same report cannot happen. Distinct from {@link #deliveries}, which bounds the series.
 * @param lastMissedFor the reporting date whose window closed unserved, recorded so listing can
 *     show the miss and so it is not re-recorded on every later tick
 */
@Document(collection = "reminders")
@CompoundIndex(name = "reminders_state_isin", def = "{'state': 1, 'isin': 1}")
public record ReminderEntity(

		@Id String id,

		/** The instrument this is about. Null only for an instant that names no holding. */
		String isin,

		/** The user's own words, stored as given and never rewritten. */
		String text,

		AnchorKind anchor,

		/** Set for {@link AnchorKind#AT} only. */
		Instant at,

		/** Set for {@link AnchorKind#BEFORE_EARNINGS}: how many trading days ahead of the report. */
		Integer offsetDays,

		/** The civil time of day the reminder is owed at, in the market-hours zone. */
		LocalTime offsetTime,

		Integer limit,

		int deliveries,

		LocalDate lastFiredFor,

		LocalDate lastMissedFor,

		ReminderState state,

		/** Filled by the auditing callback, which runs on a save and never on an update document. */
		@CreatedDate Instant createdAt,

		String createdBy,

		@LastModifiedDate Instant updatedAt,

		/** Optimistic locking, because two machines write to the same account. */
		@Version Long version) {

	/**
	 * The anchor and its instant agree, always.
	 *
	 * <p>An anchor that says {@code AT} with no instant resolves to nothing for ever: stored,
	 * listed as pending, and unable to fire. {@link capital.scalable.agent.reminders.service
	 * .ReminderService} already refuses that on the way in, but a caller is not an invariant.
	 */
	public ReminderEntity {
		if ((anchor == AnchorKind.AT) != Objects.nonNull(at)) {
			throw new IllegalArgumentException(
					"an instant anchor needs its instant, and only it has one; got " + anchor);
		}
	}

	/** Unbounded is null rather than a sentinel, so "no limit" cannot be confused with a count. */
	public boolean isUnbounded() {
		return Objects.isNull(this.limit);
	}

	/** Whether the series has room for another card. */
	public boolean hasDeliveriesLeft() {
		return isUnbounded() || this.deliveries < this.limit;
	}

	/** True when this delivery would be the last the user ever gets from this reminder. */
	public boolean isFinalDelivery() {
		return !isUnbounded() && this.deliveries + 1 >= this.limit;
	}

	/** Already spoken for this event, either by delivering or by missing its window. */
	public boolean hasSettled(LocalDate event) {
		return Objects.equals(this.lastFiredFor, event) || Objects.equals(this.lastMissedFor, event);
	}
}
