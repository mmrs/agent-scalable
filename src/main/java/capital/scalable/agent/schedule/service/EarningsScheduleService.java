package capital.scalable.agent.schedule.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.EarningsReactionProperties;
import capital.scalable.agent.market.service.EarningsCalendarSweepService;
import capital.scalable.agent.reports.model.EarningsReactionReport;
import capital.scalable.agent.reports.service.EarningsReactionService;
import capital.scalable.agent.schedule.model.EarningsHit;
import capital.scalable.agent.schedule.model.EarningsReaction;

import org.springframework.scheduling.annotation.Scheduled;

/**
 * Pushes the earnings digest to Telegram at the configured times, as the retired system did.
 *
 * <p>The replacement had only {@code earnings_calendar}, which answers when asked. A digest you
 * have to ask for is one you ask for after you already knew, so this restores the push.
 *
 * <p>Times are a list, which no {@code @Scheduled} expression can express, so this ticks every minute
 * and fires on the minute that matches — or late, when the shared scheduler thread was busy past a
 * slot. The tick is nearly free, and the slots stay readable as clock times rather than cron strings.
 */
@Slf4j
@RequiredArgsConstructor
public class EarningsScheduleService {

	private final EarningsDigestService digest;

	/**
	 * Re-asks about the handful of names dated inside the settle-back window, immediately before
	 * the pass reads them.
	 *
	 * <p>A step of the pass rather than a timer of its own, so it cannot drift out of step with the
	 * thing it exists to feed.
	 *
	 * <p>Without it the digest could no longer card a company pending in the morning and reported
	 * at night: the actual is published after the date, and the daily sweep has not looked again.
	 */
	private final EarningsCalendarSweepService calendar;

	private final AlertDeliveryService delivery;

	/** Read at each use, so a changed setting applies without a restart. */
	private final Supplier<EarningsProperties> properties;

	/** The reaction windows the first slot names; the report's own measurement, not a copy. */
	private final EarningsReactionService reactions;

	/** Read at each use, so a changed setting applies without a restart. */
	private final Supplier<EarningsReactionProperties> reactionSettings;

	private final Clock clock;

	private final ZoneId zone;

	/**
	 * The slot last fired, so a minute cannot fire twice.
	 *
	 * <p>Deliberately in memory only. Each pass re-fires on whatever is true right now — that is how the
	 * same company cards as pending in the morning and reported at night — so the only thing worth
	 * suppressing is a second tick inside the same minute, which a restart cannot meaningfully outlive.
	 */
	private ZonedDateTime lastFired;

	/**
	 * The previous tick, so a slot the scheduler slept through still fires.
	 *
	 * <p>The monitor shares this scheduler thread and a cycle can overrun a minute, so matching only
	 * the exact slot minute meant a tick at :16 found 15:15 unmatched and the digest never went out.
	 * The slot was missed by the thread, not by the clock.
	 *
	 * <p>Null on the first tick, which also stops slots from before the process existed being
	 * replayed on boot.
	 */
	private ZonedDateTime lastTick;

	@Scheduled(cron = "${agent.earnings.cron}")
	// The global agent.schedule.lock-at-most-for is the one lock policy; a per-ticker
	// override is possible via the annotation, and deliberately not pre-wired.
	@SchedulerLock(name = "earnings-tick")
	public void tick() {
		try {
			runIfDue(ZonedDateTime.now(this.clock).withZoneSameInstant(this.zone));
		}
		catch (RuntimeException ex) {
			// A throwing scheduled task is never rescheduled, which would end the digest with no
			// signal beyond an absence of cards.
			log.error("Earnings digest failed", ex);
		}
	}

	/**
	 * Runs the digest when {@code now} lands on — or has moved past — a configured slot, and
	 * reports whether it did.
	 *
	 * <p>The minute is matched rather than the instant, because the tick cannot be relied on to land on
	 * the second. A slot that fell between the previous tick and this one fires late rather than never: a
	 * busy scheduler thread must cost minutes, not the day's digest.
	 *
	 * <p>When several slots fell in that gap, only the newest fires — the digest reports what is true now,
	 * and two back-to-back passes would say the same thing twice.
	 *
	 * <p>Catch-up is bounded to the current day: slots are derived from {@code now}'s date, so a stall
	 * that crosses midnight (or ends on an excluded day) loses the previous day's slot. Accepted — with
	 * the shipped 22:45 slot that takes a 75-minute stall, and a late digest would misreport the day.
	 */
	synchronized boolean runIfDue(ZonedDateTime now) {
		ZonedDateTime previous = this.lastTick;
		ZonedDateTime firedBefore = this.lastFired;
		this.lastTick = now;

		if (!this.properties.get().isEnabled()) {
			return false;
		}
		if (!this.properties.get().days().contains(now.getDayOfWeek())) {
			// Companies report on trading days, so a slot landing on a weekend never fires at all
			// rather than firing and finding nothing.
			return false;
		}
		LocalTime minute = now.toLocalTime().withSecond(0).withNano(0);

		ZonedDateTime due = null;
		for (LocalTime time : this.properties.get().times()) {
			ZonedDateTime slot = now.with(time).withSecond(0).withNano(0);
			if (slot.isAfter(now)) {
				continue;
			}
			// On the first tick only the current minute counts — a slot from before the process
			// existed is not a miss, it is history.
			boolean reachable = Objects.isNull(previous)
					? time.withSecond(0).withNano(0).equals(minute)
					: slot.isAfter(previous);
			if (reachable && (Objects.isNull(due) || slot.isAfter(due))) {
				due = slot;
			}
		}
		if (Objects.isNull(due)) {
			return false;
		}
		if (Objects.nonNull(this.lastFired) && this.lastFired.isEqual(due)) {
			return false;
		}
		this.lastFired = due;
		if (!due.toLocalTime().equals(minute)) {
			log.warn("Earnings digest slot {} fired late, at {} — the scheduler thread was busy "
					+ "past the slot minute.", due.toLocalTime(), now.toLocalTime());
		}

		// Before the pass reads the store, not after: the whole point is that what it reads is
		// current. A failure here is not allowed to cost the digest — a slightly stale card is
		// worth more than no card, and the entries were already stored by the last full sweep.
		try {
			this.calendar.refreshNear();
		}
		catch (RuntimeException ex) {
			log.warn("Earnings near refresh failed before the digest pass ({}: {}); the pass reads "
					+ "what the last sweep stored.", ex.getClass().getSimpleName(), ex.getMessage());
		}

		// A throw past this point gives the slot back: the tick state is rolled back so the
		// next minute finds the slot still reachable and retries.
		//
		// Consuming it first meant one transient snapshot failure at 08:00 cost the whole day's
		// digest — indistinguishable, on the phone, from a quiet day.
		EarningsDigestService.Pass pass;
		try {
			pass = this.digest.run(now.toLocalDate(), now.toLocalTime());
		}
		catch (RuntimeException ex) {
			// Just before the slot, not the raw previous: a failure on the very first tick would
			// otherwise roll back to null and re-enter first-tick semantics, whose exact-minute
			// guard eats the retry.
			this.lastTick = Objects.isNull(previous) ? due.minusSeconds(1) : previous;
			this.lastFired = firedBefore;
			throw ex;
		}
		if (!pass.evaluated()) {
			// Nothing is sent. "No earnings today" is a claim about the day, and this pass could
			// not look — on a fresh deploy the boot sweep is still running, and announcing an
			// empty calendar as an empty day is a false negative straight to the user's phone.
			log.warn("Earnings digest slot {} produced no answer: {}. Nothing delivered.",
					due.toLocalTime(), pass.reason());
			return true;
		}
		if (pass.hits().isEmpty()) {
			deliverReactionsIfFirst(due);
			deliverYesterdayIfFirst(due, now.toLocalDate());
			AlertDeliveryService.Result none = this.delivery.deliverNoEarnings(pass.horizon(),
					pass.candidates(), pass.small());
			log.info("Earnings digest: nothing carded {} · {} candidate(s) checked · {} · "
					+ "{} sent, {} failed", pass.horizon(), pass.candidates(), pass.reason(),
					none.sent(), none.failed());
			return true;
		}
		deliverReactionsIfFirst(due);
		deliverYesterdayIfFirst(due, now.toLocalDate());
		AlertDeliveryService.Result result = this.delivery.deliverEarnings(pass.hits());
		log.info("Earnings digest: {} reporting {} · {} sent, {} failed", pass.hits().size(),
				pass.horizon(), result.sent(), result.failed());
		return true;
	}

	/**
	 * The morning block, ahead of the cards, in the day's earliest slot only.
	 *
	 * <p>A failure here is logged and costs nothing else: the cards are the digest, this is extra.
	 */
	private void deliverReactionsIfFirst(ZonedDateTime due) {
		if (!isFirstSlot(due) || this.reactionSettings.get().digestWindows().isEmpty()) {
			return;
		}
		try {
			List<EarningsReaction> closed = this.reactions
					.closedAtLastClose(this.reactionSettings.get().digestWindows()).stream()
					.map(EarningsScheduleService::reaction).toList();
			if (closed.isEmpty()) {
				return;
			}
			AlertDeliveryService.Result result = this.delivery.deliverEarningsReactions(closed);
			log.info("Earnings reactions: {} window(s) closed · {} sent, {} failed", closed.size(),
					result.sent(), result.failed());
		}
		catch (RuntimeException ex) {
			log.warn("Earnings reaction block skipped: {}: {}", ex.getClass().getSimpleName(),
					ex.getMessage());
		}
	}

	private boolean isFirstSlot(ZonedDateTime due) {
		LocalTime first = this.properties.get().times().stream().min(LocalTime::compareTo).orElse(null);
		return Objects.nonNull(first) && first.withSecond(0).withNano(0).equals(due.toLocalTime());
	}

	/**
	 * Cards for names that reported on the last trading day, in the day's earliest slot only.
	 *
	 * <p>Catches a company whose stored date was a day off, so it never carded as reporting. A
	 * failure is logged and costs nothing else.
	 */
	private void deliverYesterdayIfFirst(ZonedDateTime due, LocalDate today) {
		if (!isFirstSlot(due)) {
			return;
		}
		try {
			List<EarningsHit> reported = this.digest.reportedSince(today);
			if (reported.isEmpty()) {
				return;
			}
			AlertDeliveryService.Result result = this.delivery.deliverEarnings(reported);
			log.info("Earnings reported since the last digest day: {} · {} sent, {} failed",
					reported.size(), result.sent(), result.failed());
		}
		catch (RuntimeException ex) {
			log.warn("Earnings catch-up skipped: {}: {}", ex.getClass().getSimpleName(),
					ex.getMessage());
		}
	}

	private static EarningsReaction reaction(EarningsReactionService.Closed closed) {
		EarningsReactionReport.Event event = closed.event();
		EarningsReactionReport.Window window = closed.window();
		return new EarningsReaction(event.name(), event.symbol(),
				event.tag() == EarningsReactionReport.Tag.HELD, event.reportedOn(), window.days(),
				window.percent(), window.measured() ? null : window.state().reason());
	}
}
