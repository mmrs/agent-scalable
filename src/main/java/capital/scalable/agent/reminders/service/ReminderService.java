package capital.scalable.agent.reminders.service;

import java.util.Locale;
import org.springframework.dao.OptimisticLockingFailureException;
import capital.scalable.agent.reminders.model.ResolvedDue;
import java.time.LocalDate;
import java.time.Clock;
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

	private final Clock clock;

	public ReminderService(ReminderRepository reminders, ReminderResolverService resolver,
			ActivityService activity, Clock clock) {
		this.reminders = reminders;
		this.resolver = resolver;
		this.activity = activity;
		this.clock = clock;
	}

	/**
	 * Record what the user asked to be told.
	 *
	 * @param limit how many deliveries this may make, or null for unbounded
	 * @throws IllegalArgumentException naming what is wrong, because a reminder silently stored in
	 *     a shape that can never fire is indistinguishable from one that was never created
	 */
	public ReminderEntity create(String instrument, String text, AnchorKind anchor, Instant at,
			Integer offsetDays, LocalTime offsetTime, Integer limit, String createdBy) {
		String isin = StringUtils.hasText(instrument) ? instrument.strip().toUpperCase(Locale.ROOT) : null;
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
			if (!at.isAfter(this.clock.instant())) {
				throw new IllegalArgumentException("that time has already passed; name a later one "
						+ "(a date without a time means the start of that day)");
			}
		}
		else {
			requireInstrument(isin, offsetTime);
		}
		ReminderEntity asked = pending(isin, text, anchor, at, offsetDays, offsetTime, limit, null, createdBy);
		Optional<ResolvedDue> lapsed = anchor == AnchorKind.BEFORE_EARNINGS
				? this.resolver.resolve(asked).filter(this.resolver::lapsed) : Optional.empty();
		if (lapsed.isPresent()) {
			LocalDate event = lapsed.get().event();
			if (Objects.equals(limit, 1)) {
				throw new IllegalArgumentException("the time to remind you before the report on " + event
						+ " has already passed; choose a later lead or time, such as before-close");
			}
			// The later reports can still fire; this one is on record as missed from the start.
			asked = pending(isin, text, anchor, at, offsetDays, offsetTime, limit, event, createdBy);
		}
		ReminderEntity saved = this.reminders.save(asked);
		this.activity.record(Kind.REMINDER_SET, "Reminder set" + (StringUtils.hasText(isin)
				? " for " + isin : "") + ": “" + text + "”", "agent · " + createdBy);
		return saved;
	}

	private static ReminderEntity pending(String isin, String text, AnchorKind anchor, Instant at,
			Integer offsetDays, LocalTime offsetTime, Integer limit, LocalDate missedFor, String createdBy) {
		return new ReminderEntity(null, isin, text, anchor, at, offsetDays, offsetTime, limit, 0, null,
				missedFor, ReminderState.PENDING, null, createdBy, null, null);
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
		if (!isin.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")) {
			// The calendar is matched by ISIN alone, so anything else would wait for ever.
			throw new IllegalArgumentException("'" + isin + "' is not an ISIN; an earnings reminder needs one, "
					+ "not a name or a ticker");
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
	public Optional<LocalDate> resolvedEvent(ReminderEntity reminder) {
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
	 * @param by who stopped it, as Activity shows it
	 * @return the reminder, or empty when no such reminder exists
	 */
	public Optional<ReminderEntity> cancel(String id, String by) {
		try {
			return cancelOnce(id, by);
		}
		catch (OptimisticLockingFailureException ex) {
			return cancelOnce(id, by);   // the tick saved a delivery of it in between
		}
	}

	private Optional<ReminderEntity> cancelOnce(String id, String by) {
		Optional<ReminderEntity> found = this.reminders.find(id);
		if (found.isEmpty() || found.get().state() == ReminderState.CANCELLED) {
			return found;
		}
		ReminderEntity reminder = found.get();
		ReminderEntity stopped = this.reminders.save(new ReminderEntity(reminder.id(),
				reminder.isin(), reminder.text(), reminder.anchor(), reminder.at(),
				reminder.offsetDays(), reminder.offsetTime(), reminder.limit(),
				reminder.deliveries(), reminder.lastFiredFor(), reminder.lastMissedFor(),
				ReminderState.CANCELLED, reminder.createdAt(), reminder.createdBy(),
				reminder.updatedAt(), reminder.version()));
		this.activity.record(Kind.REMINDER_STOPPED, "Reminder stopped: “" + reminder.text() + "”", by);
		return Optional.of(stopped);
	}
}
