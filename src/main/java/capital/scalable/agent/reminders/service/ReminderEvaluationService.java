package capital.scalable.agent.reminders.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import capital.scalable.agent.config.ReminderProperties;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderCard;
import capital.scalable.agent.reminders.model.ReminderState;
import capital.scalable.agent.reminders.model.ResolvedDue;
import capital.scalable.agent.reminders.repository.ReminderRepository;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

/**
 * Which reminders are owed right now, and what becomes of the ones that are not.
 *
 * <p>Pure decision plus one write per outcome. Everything it needs is re-derived each pass, so a
 * restart mid-window changes nothing: the same rows resolve to the same answers.
 *
 * <p>Three outcomes. Owed now, owed late while the grace window is open, or missed once it has
 * closed — and a missed one is recorded, never sent.
 *
 * <p>A card warning about a report that already happened is a record of a miss dressed as a
 * prompt.
 */
@Slf4j
@Service
public class ReminderEvaluationService {

	private final ReminderRepository reminders;

	private final ReminderResolverService resolver;

	private final ReminderDelivery delivery;

	/** Read at each pass, so a changed grace applies to the next one. */
	private final Supplier<ReminderProperties> settings;

	private final ZoneId localZone;

	private final Clock clock;

	public ReminderEvaluationService(ReminderRepository reminders, ReminderResolverService resolver,
			ReminderDelivery delivery, Supplier<ReminderProperties> settings, ZoneId localZone,
			Clock clock) {
		this.reminders = reminders;
		this.resolver = resolver;
		this.delivery = delivery;
		this.settings = settings;
		this.localZone = localZone;
		this.clock = clock;
	}

	/** What one pass did, so a caller can log it without re-deriving anything. */
	public record Pass(int delivered, int missed) {
	}

	/** What one reminder did on one tick. */
	private enum Step {
		DELIVERED, MISSED, NOTHING
	}

	public Pass evaluate() {
		Instant now = this.clock.instant();
		LocalDate today = LocalDate.ofInstant(now, this.localZone);
		int delivered = 0;
		int missed = 0;

		for (ReminderEntity reminder : this.reminders.pending()) {
			// Per reminder, so one unreadable row or one failing lookup cannot take the rest of
			// the pass with it. Aborting here left every later reminder permanently unserved,
			// and nothing in the log named them.
			try {
				switch (consider(reminder, now, today)) {
					case DELIVERED -> delivered++;
					case MISSED -> missed++;
					default -> { }
				}
			}
			catch (RuntimeException ex) {
				log.error("Reminder {} could not be evaluated; the rest of the pass continues.",
						reminder.id(), ex);
			}
		}
		return new Pass(delivered, missed);
	}

	private Step consider(ReminderEntity reminder, Instant now, LocalDate today) {
		Optional<ResolvedDue> resolved = this.resolver.resolve(reminder);
		if (resolved.isEmpty()) {
			// A withdrawn projection, or a name no longer followed. Not "never" — the row waits,
			// and listing shows that its anchor currently points at nothing.
			return Step.NOTHING;
		}
		ResolvedDue due = resolved.get();
		if (reminder.hasSettled(due.event()) || now.isBefore(due.dueAt())) {
			return Step.NOTHING;
		}
		if (this.resolver.lapsed(due)) {
			recordMissed(reminder, due.event());
			return Step.MISSED;
		}
		return send(reminder, due, today) ? Step.DELIVERED : Step.NOTHING;
	}

	private boolean send(ReminderEntity reminder, ResolvedDue due, LocalDate today) {
		// Asked again: it may have been stopped while the pass was sending the ones before it.
		if (this.reminders.find(reminder.id()).filter(stored -> stored.state() == ReminderState.PENDING).isEmpty()) {
			return false;
		}
		ReminderCard card = new ReminderCard(reminder, due.event(), reminder.deliveries() + 1,
				isLate(due), reminder.isFinalDelivery(), movedFrom(reminder, due));
		if (this.delivery.deliver(card) != ReminderDelivery.Outcome.DELIVERED) {
			// Nothing stamped. The next tick tries again while the window is open; past it the
			// reminder is recorded as missed rather than delivered. The adapter has already said
			// which of suppressed or failed this was, and at the right volume.
			return false;
		}
		int deliveries = reminder.deliveries() + 1;
		try {
			this.reminders.save(withOutcome(reminder, deliveries, due.event(),
					reminder.lastMissedFor(), spentAt(reminder, deliveries)));
		}
		catch (RuntimeException ex) {
			// Sent but not stamped — the two machines the entity anticipates can collide here.
			// Named loudly because the next tick will resend: at-least-once is the deliberate
			// trade, and a duplicate the user cannot explain is the cost of it.
			log.error("Reminder {} was delivered but not stamped; it may be sent again.",
					reminder.id(), ex);
		}
		return true;
	}

	/**
	 * A reporting date that was rewritten, rather than one that simply happened.
	 *
	 * <p>Both look like "the event is not the one we last spoke for", and by the time the next
	 * card is owed both old dates are in the past — so how long ago it was cannot separate them.
	 * What does is whether the calendar still holds that day.
	 */
	private LocalDate movedFrom(ReminderEntity reminder, ResolvedDue due) {
		LocalDate spokenFor = reminder.lastFiredFor();
		if (Objects.isNull(spokenFor) || spokenFor.equals(due.event())
				|| this.resolver.stillDatedOn(reminder.isin(), spokenFor)) {
			return null;
		}
		return spokenFor;
	}

	/** Late once a whole tick has passed since it fell due — one tick is ordinary timing. */
	private boolean isLate(ResolvedDue due) {
		return this.clock.instant().isAfter(due.dueAt().plus(this.settings.get().tick()));
	}

	/**
	 * A miss costs no delivery — the next report is a different event the user still asked about.
	 *
	 * <p>Except for an instant anchor, which resolves to the same event for ever. Left pending it
	 * would be re-read on every tick until the database is emptied, and counted as waiting by the
	 * status while being unable to fire.
	 */
	private void recordMissed(ReminderEntity reminder, LocalDate event) {
		boolean canNeverFireAgain = reminder.anchor() == AnchorKind.AT;
		log.info("Reminder {} missed its window for {}; recording rather than sending late.",
				reminder.id(), event);
		this.reminders.save(withOutcome(reminder, reminder.deliveries(), reminder.lastFiredFor(),
				event, canNeverFireAgain ? ReminderState.SPENT : reminder.state()));
	}

	/**
	 * Missing an event does not end a reminder that has deliveries left — the next report is a
	 * different event, and the user asked about that one too.
	 */
	private static ReminderState spentAt(ReminderEntity reminder, int deliveries) {
		boolean exhausted = !reminder.isUnbounded() && deliveries >= reminder.limit();
		return exhausted ? ReminderState.SPENT : ReminderState.PENDING;
	}

	private static ReminderEntity withOutcome(ReminderEntity reminder, int deliveries,
			LocalDate firedFor, LocalDate missedFor, ReminderState state) {
		return new ReminderEntity(reminder.id(), reminder.isin(), reminder.text(),
				reminder.anchor(), reminder.at(), reminder.offsetDays(), reminder.offsetTime(),
				reminder.limit(), deliveries, firedFor, missedFor, state, reminder.createdAt(),
				reminder.createdBy(), reminder.updatedAt(), reminder.version());
	}
}
