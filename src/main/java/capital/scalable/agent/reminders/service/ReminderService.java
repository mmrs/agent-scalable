package capital.scalable.agent.reminders.service;

import java.time.Instant;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderState;
import capital.scalable.agent.reminders.repository.ReminderRepository;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Recording, listing and withdrawing reminders.
 *
 * <p>The rules a reminder must satisfy live here rather than at the tool surface, so a reminder
 * created from an editor session and one created from chat cannot be validated differently.
 */
@Service
public class ReminderService {

	private final ReminderRepository reminders;

	private final ReminderResolverService resolver;

	private final ActivityService activity;

	public ReminderService(ReminderRepository reminders, ReminderResolverService resolver,
			ActivityService activity) {
		this.reminders = reminders;
		this.resolver = resolver;
		this.activity = activity;
	}

	/**
	 * Record what the user asked to be told.
	 *
	 * @param limit how many deliveries this may make, or null for unbounded
	 * @throws IllegalArgumentException naming what is wrong, because a reminder silently stored in
	 *     a shape that can never fire is indistinguishable from one that was never created
	 */
	public ReminderEntity create(String isin, String text, AnchorKind anchor, Instant at,
			Integer offsetDays, LocalTime offsetTime, Integer limit, String createdBy) {
		if (!StringUtils.hasText(text)) {
			throw new IllegalArgumentException("a reminder needs the text to remind you with");
		}
		Objects.requireNonNull(anchor, "a reminder needs an anchor");
		if (Objects.nonNull(limit) && limit < 1) {
			throw new IllegalArgumentException(
					"a delivery limit is one or more, or absent for unbounded; got " + limit);
		}
		if (anchor == AnchorKind.AT) {
			requireInstant(at, limit);
		}
		else {
			requireInstrument(isin, offsetTime);
		}
		ReminderEntity saved = this.reminders.save(new ReminderEntity(null, isin, text, anchor, at,
				offsetDays, offsetTime, limit, 0, null, null, ReminderState.PENDING, null,
				createdBy, null, null));
		this.activity.record(Kind.REMINDER_SET, "Reminder set" + (StringUtils.hasText(isin)
				? " for " + isin : "") + ": “" + text + "”", "agent · " + createdBy);
		return saved;
	}

	private static void requireInstant(Instant at, Integer limit) {
		Objects.requireNonNull(at, "a reminder anchored to an instant needs the instant");
		if (Objects.nonNull(limit) && limit > 1) {
			throw new IllegalArgumentException(
					"an instant resolves to a single event, so it is delivered once; only an "
							+ "earnings anchor recurs");
		}
		if (Objects.isNull(limit)) {
			throw new IllegalArgumentException(
					"an instant resolves to a single event, so it cannot be unbounded; only an "
							+ "earnings anchor recurs");
		}
	}

	private static void requireInstrument(String isin, LocalTime offsetTime) {
		if (!StringUtils.hasText(isin)) {
			throw new IllegalArgumentException(
					"an earnings anchor names the instrument whose report it waits for");
		}
		Objects.requireNonNull(offsetTime, "an earnings anchor needs the time of day it is owed");
	}

	/** Everything recorded, newest first, whatever state it is in. */
	public List<ReminderEntity> all() {
		return this.reminders.all().stream()
				.sorted(Comparator.comparing(ReminderEntity::createdAt,
						Comparator.nullsLast(Comparator.reverseOrder())))
				.toList();
	}

	/** Where a reminder's anchor points right now, for a reader deciding whether to cancel it. */
	public Optional<java.time.LocalDate> resolvedEvent(ReminderEntity reminder) {
		return this.resolver.resolve(reminder).map(due -> due.event());
	}

	/**
	 * Withdraw a reminder.
	 *
	 * <p>The only thing that stops an unbounded one, so it works whatever the reminder has already
	 * done — cancelling something that has fired three times stops the fourth.
	 *
	 * <p>Idempotent: stopping one already stopped returns it unchanged rather than empty. Empty
	 * meant both "already stopped" and "no such reminder", so re-issuing a stop told the user
	 * their reminder did not exist.
	 *
	 * @return the reminder, or empty when no such reminder exists
	 */
	public Optional<ReminderEntity> cancel(String id) {
		Optional<ReminderEntity> found = this.reminders.find(id);
		if (found.isEmpty() || found.get().state() == ReminderState.CANCELLED) {
			return found;
		}
		this.activity.record(Kind.REMINDER_STOPPED, "Reminder stopped: “" + found.get().text() + "”",
				"agent");
		return found.map(reminder -> this.reminders.save(new ReminderEntity(reminder.id(),
				reminder.isin(), reminder.text(), reminder.anchor(), reminder.at(),
				reminder.offsetDays(), reminder.offsetTime(), reminder.limit(),
				reminder.deliveries(), reminder.lastFiredFor(), reminder.lastMissedFor(),
				ReminderState.CANCELLED, reminder.createdAt(), reminder.createdBy(),
				reminder.updatedAt(), reminder.version())));
	}
}
