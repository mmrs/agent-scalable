package capital.scalable.agent.schedule;

import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import capital.scalable.agent.chat.AlertDelivery;
import capital.scalable.agent.config.EarningsProperties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Pushes the earnings digest to Telegram at the configured times, as the retired system did.
 *
 * <p>The replacement had only {@code get_earnings_calendar}, which answers when asked. A digest you
 * have to ask for is one you ask for after you already knew, so this restores the push.
 *
 * <p>Times are a list, which no {@code @Scheduled} expression can express, so this ticks every
 * minute and fires on the minute that matches — or late, when the shared scheduler thread was busy
 * past a slot. The tick is nearly free — it compares a time against a short list and returns — and
 * it keeps the configured slots readable as clock times rather than as three separate cron
 * strings.
 */
public class EarningsSchedule {

	private static final Logger log = LoggerFactory.getLogger(EarningsSchedule.class);

	private final EarningsDigest digest;

	private final AlertDelivery delivery;

	private final EarningsProperties properties;

	private final Clock clock;

	private final ZoneId zone;

	/**
	 * The slot last fired, so a minute cannot fire twice.
	 *
	 * <p>Deliberately in memory only. Each pass re-fires on whatever is true right now — that is
	 * how the same company cards as pending in the morning and reported at night — so the only
	 * thing worth suppressing is a second tick inside the same minute, which a restart cannot
	 * meaningfully outlive.
	 */
	private ZonedDateTime lastFired;

	/**
	 * The previous tick, so a slot the scheduler slept through still fires.
	 *
	 * <p>The monitor and this schedule share one scheduler thread, and a monitor cycle can
	 * overrun a minute — one hung send is most of one. Matching only the exact slot minute meant
	 * a tick landing at :16 saw that 15:15 matched nothing and the day's digest silently never
	 * went out. A slot that fell between two ticks was missed by the thread, not by the clock.
	 * Null on the first tick, which is also the guard against replaying slots from before the
	 * process existed — cron on the retired system fired late when busy, but never on boot.
	 */
	private ZonedDateTime lastTick;

	public EarningsSchedule(EarningsDigest digest, AlertDelivery delivery,
			EarningsProperties properties, Clock clock, ZoneId zone) {
		this.digest = digest;
		this.delivery = delivery;
		this.properties = properties;
		this.clock = clock;
		this.zone = zone;
	}

	@Scheduled(fixedRateString = "${agent.earnings.tick}")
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
	 * <p>The minute is matched rather than the instant, because the tick cannot be relied on to
	 * land on the second. A slot that fell between the previous tick and this one fires late
	 * rather than never: a busy scheduler thread must cost minutes, not the day's digest. When
	 * several slots fell in that gap, only the newest fires — the digest reports what is true
	 * now, and two back-to-back passes would say the same thing twice.
	 *
	 * <p>Catch-up is bounded to the current day: slots are derived from {@code now}'s date, so a
	 * stall that crosses midnight (or ends on an excluded day) loses the previous day's slot.
	 * Accepted — with the shipped 22:45 slot that takes a stall past 75 minutes, and a digest
	 * fired after midnight would report the wrong day's earnings anyway.
	 */
	synchronized boolean runIfDue(ZonedDateTime now) {
		ZonedDateTime previous = this.lastTick;
		this.lastTick = now;

		if (!this.properties.isEnabled()) {
			return false;
		}
		if (!this.properties.days().contains(now.getDayOfWeek())) {
			// Companies report on trading days, so a slot landing on a weekend never fires at all
			// rather than firing and finding nothing.
			return false;
		}
		LocalTime minute = now.toLocalTime().withSecond(0).withNano(0);

		ZonedDateTime due = null;
		for (LocalTime time : this.properties.times()) {
			ZonedDateTime slot = now.with(time).withSecond(0).withNano(0);
			if (slot.isAfter(now)) {
				continue;
			}
			// On the first tick only the current minute counts — a slot from before the process
			// existed is not a miss, it is history.
			boolean reachable = previous == null
					? time.withSecond(0).withNano(0).equals(minute)
					: slot.isAfter(previous);
			if (reachable && (due == null || slot.isAfter(due))) {
				due = slot;
			}
		}
		if (due == null) {
			return false;
		}
		if (this.lastFired != null && this.lastFired.isEqual(due)) {
			return false;
		}
		this.lastFired = due;
		if (!due.toLocalTime().equals(minute)) {
			log.warn("Earnings digest slot {} fired late, at {} — the scheduler thread was busy "
					+ "past the slot minute.", due.toLocalTime(), now.toLocalTime());
		}

		EarningsDigest.Pass pass = this.digest.run(now.toLocalDate(), now.toLocalTime());
		if (pass.hits().isEmpty()) {
			log.info("Earnings digest: nothing reporting {} · {} candidate(s) checked · {}",
					pass.horizon(), pass.candidates(), pass.reason());
			return true;
		}
		AlertDelivery.Result result = this.delivery.deliverEarnings(pass.hits());
		log.info("Earnings digest: {} reporting {} · {} sent, {} failed", pass.hits().size(),
				pass.horizon(), result.sent(), result.failed());
		return true;
	}
}
