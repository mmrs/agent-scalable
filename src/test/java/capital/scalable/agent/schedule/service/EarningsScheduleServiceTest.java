package capital.scalable.agent.schedule.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.schedule.model.EarningsHit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * When the digest fires, and — more importantly — when it does not.
 *
 * <p>The trap this exists for is the minute tick. A schedule that fires on "the configured time
 * has arrived" fires on every tick of that minute, so three cards become sixty.
 */
class EarningsScheduleServiceTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	/** Captures cards instead of sending them; no Telegram client is ever constructed. */
	private static final class CapturingDelivery extends AlertDeliveryService {

		private final List<EarningsHit> delivered = new ArrayList<>();

		/** "horizon/candidates" per empty pass announced, so the arguments are asserted too. */
		private final List<String> announcedNothing = new ArrayList<>();

		CapturingDelivery() {
			super(null, null, null, "chat", "EUR", null);
		}

		@Override
		public Result deliverEarnings(List<EarningsHit> hits) {
			this.delivered.addAll(hits);
			return new Result(hits.size(), 0);
		}

		@Override
		public Result deliverNoEarnings(String horizon, int candidates) {
			this.announcedNothing.add(horizon + "/" + candidates);
			return new Result(1, 0);
		}
	}

	/** A digest whose result the test dictates, counting how often it was asked. */
	private static final class CountingDigest extends EarningsDigestService {

		private int passes;

		private final List<EarningsHit> hits;

		CountingDigest(List<EarningsHit> hits) {
			super(null, null, null, null);
			this.hits = hits;
		}

		@Override
		public Pass run(LocalDate today, LocalTime now) {
			this.passes++;
			return new Pass(this.hits, 1, "today", "ok");
		}
	}

	private static EarningsHit hit() {
		return new EarningsHit("US1", "Apple Inc", "AAPL", "today", false, false,
				new BigDecimal("1.0"), null, null, 1, null, null, null, null, true);
	}

	private static EarningsProperties settings(boolean enabled, List<LocalTime> times,
			List<DayOfWeek> days) {
		return new EarningsProperties(enabled, times, days, LocalTime.of(23, 45),
				Duration.ofMinutes(1), BigDecimal.ZERO, true, true);
	}

	private static EarningsScheduleService schedule(CountingDigest digest, CapturingDelivery delivery,
			EarningsProperties settings) {
		return new EarningsScheduleService(digest, delivery, settings, Clock.systemUTC(), BERLIN);
	}

	private static ZonedDateTime at(String date, int hour, int minute, int second) {
		return ZonedDateTime.of(LocalDate.parse(date), LocalTime.of(hour, minute, second), BERLIN);
	}

	@Test
	@DisplayName("fires on a configured slot and delivers what the pass found")
	void firesOnSlot() {
		CountingDigest digest = new CountingDigest(List.of(hit()));
		CapturingDelivery delivery = new CapturingDelivery();

		boolean fired = schedule(digest, delivery,
				settings(true, List.of(LocalTime.of(7, 30)), List.of(DayOfWeek.MONDAY)))
				.runIfDue(at("2026-08-10", 7, 30, 0));

		assertThat(fired).isTrue();
		assertThat(digest.passes).isEqualTo(1);
		assertThat(delivery.delivered).hasSize(1);
	}

	@Test
	@DisplayName("a slot fires once, however many ticks land inside its minute")
	void oncePerSlot() {
		CountingDigest digest = new CountingDigest(List.of(hit()));
		CapturingDelivery delivery = new CapturingDelivery();
		EarningsScheduleService schedule = schedule(digest, delivery,
				settings(true, List.of(LocalTime.of(7, 30)), List.of(DayOfWeek.MONDAY)));

		assertThat(schedule.runIfDue(at("2026-08-10", 7, 30, 0))).isTrue();
		assertThat(schedule.runIfDue(at("2026-08-10", 7, 30, 20))).isFalse();
		assertThat(schedule.runIfDue(at("2026-08-10", 7, 30, 59))).isFalse();

		assertThat(digest.passes).isEqualTo(1);
		assertThat(delivery.delivered).hasSize(1);
	}

	@Test
	@DisplayName("the same slot on the next week fires again")
	void nextOccurrenceFires() {
		CountingDigest digest = new CountingDigest(List.of(hit()));
		EarningsScheduleService schedule = schedule(digest, new CapturingDelivery(),
				settings(true, List.of(LocalTime.of(7, 30)), List.of(DayOfWeek.MONDAY)));

		schedule.runIfDue(at("2026-08-10", 7, 30, 0));
		assertThat(schedule.runIfDue(at("2026-08-17", 7, 30, 0))).isTrue();
		assertThat(digest.passes).isEqualTo(2);
	}

	@Test
	@DisplayName("every configured slot fires, and only those minutes")
	void everySlot() {
		CountingDigest digest = new CountingDigest(List.of(hit()));
		EarningsScheduleService schedule = schedule(digest, new CapturingDelivery(),
				settings(true, List.of(LocalTime.of(7, 30), LocalTime.of(15, 15),
						LocalTime.of(22, 45)), List.of(DayOfWeek.MONDAY)));

		assertThat(schedule.runIfDue(at("2026-08-10", 7, 29, 0))).isFalse();
		assertThat(schedule.runIfDue(at("2026-08-10", 7, 30, 0))).isTrue();
		assertThat(schedule.runIfDue(at("2026-08-10", 7, 31, 0))).isFalse();
		assertThat(schedule.runIfDue(at("2026-08-10", 15, 15, 0))).isTrue();
		assertThat(schedule.runIfDue(at("2026-08-10", 22, 45, 0))).isTrue();

		assertThat(digest.passes).isEqualTo(3);
	}

	@Test
	@DisplayName("a slot the scheduler slept through fires late, not never")
	void delayedTickFiresTheMissedSlot() {
		// The monitor and this schedule share one scheduler thread, and a cycle can overrun the
		// slot minute. Matching only the exact minute meant the tick at :16 saw that 15:15
		// matched nothing — and the day's after-close digest silently never went out.
		CountingDigest digest = new CountingDigest(List.of(hit()));
		EarningsScheduleService schedule = schedule(digest, new CapturingDelivery(),
				settings(true, List.of(LocalTime.of(15, 15)), List.of(DayOfWeek.MONDAY)));

		assertThat(schedule.runIfDue(at("2026-08-10", 15, 14, 30))).isFalse();
		assertThat(schedule.runIfDue(at("2026-08-10", 15, 16, 10)))
				.as("the 15:15 slot fell between the two ticks and must still fire")
				.isTrue();
		assertThat(schedule.runIfDue(at("2026-08-10", 15, 17, 10)))
				.as("the late fire consumed the slot — it must not fire twice")
				.isFalse();

		assertThat(digest.passes).isEqualTo(1);
	}

	@Test
	@DisplayName("the first tick after startup never replays slots from before the process")
	void startupDoesNotReplayHistory() {
		// Cron on the retired system fired late when the machine was busy, but never on boot.
		// A process starting at 09:00 has no claim on the 07:30 slot it was not alive for.
		CountingDigest digest = new CountingDigest(List.of(hit()));
		EarningsScheduleService schedule = schedule(digest, new CapturingDelivery(),
				settings(true, List.of(LocalTime.of(7, 30)), List.of(DayOfWeek.MONDAY)));

		assertThat(schedule.runIfDue(at("2026-08-10", 9, 0, 0))).isFalse();
		assertThat(digest.passes).isZero();
	}

	@Test
	@DisplayName("a stall spanning several slots fires the newest once, not all of them")
	void longStallFiresOnlyTheNewestSlot() {
		// The digest reports what is true now; two back-to-back passes would say the same thing
		// twice to the same phone.
		CountingDigest digest = new CountingDigest(List.of(hit()));
		EarningsScheduleService schedule = schedule(digest, new CapturingDelivery(),
				settings(true, List.of(LocalTime.of(7, 30), LocalTime.of(15, 15)),
						List.of(DayOfWeek.MONDAY)));

		assertThat(schedule.runIfDue(at("2026-08-10", 7, 0, 0))).isFalse();
		assertThat(schedule.runIfDue(at("2026-08-10", 16, 0, 0))).isTrue();

		assertThat(digest.passes).isEqualTo(1);
	}

	@Test
	@DisplayName("a slot landing on an excluded day never fires at all")
	void excludedDay() {
		CountingDigest digest = new CountingDigest(List.of(hit()));
		EarningsScheduleService schedule = schedule(digest, new CapturingDelivery(),
				settings(true, List.of(LocalTime.of(7, 30)),
						List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
								DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)));

		assertThat(schedule.runIfDue(at("2026-08-15", 7, 30, 0))).isFalse();   // Saturday
		assertThat(schedule.runIfDue(at("2026-08-16", 7, 30, 0))).isFalse();   // Sunday
		assertThat(digest.passes).isZero();
	}

	@Test
	@DisplayName("disabled means the pass never runs, not that its cards are dropped")
	void disabled() {
		CountingDigest digest = new CountingDigest(List.of(hit()));
		CapturingDelivery delivery = new CapturingDelivery();

		assertThat(schedule(digest, delivery,
				settings(false, List.of(LocalTime.of(7, 30)), List.of(DayOfWeek.MONDAY)))
				.runIfDue(at("2026-08-10", 7, 30, 0))).isFalse();

		assertThat(digest.passes).isZero();
		assertThat(delivery.delivered).isEmpty();
	}

	@Test
	@DisplayName("a manual run and a slot cannot disagree about what tomorrow means")
	void manualAndScheduledShareTheHorizon() {
		// The tool names the horizon; the schedule derives it from the clock. Both go through
		// runOn, so the only difference between them is who decided — not what the word means.
		RecordingDigest digest = new RecordingDigest();

		digest.run(LocalDate.of(2026, 8, 9), LocalTime.of(23, 45));
		assertThat(digest.lastHorizon).isEqualTo("tomorrow");

		digest.run(LocalDate.of(2026, 8, 9), LocalTime.of(23, 44));
		assertThat(digest.lastHorizon).isEqualTo("today");

		digest.runOn(LocalDate.of(2026, 8, 9), "tomorrow");
		assertThat(digest.lastHorizon).isEqualTo("tomorrow");
	}

	/** A digest that records the horizon it was asked for instead of looking anything up. */
	private static final class RecordingDigest extends EarningsDigestService {

		private String lastHorizon;

		RecordingDigest() {
			super(null, null, null, new EarningsProperties(true, List.of(LocalTime.of(7, 30)),
					List.of(DayOfWeek.MONDAY), LocalTime.of(23, 45), Duration.ofMinutes(1),
					BigDecimal.ZERO, true, true));
		}

		@Override
		public Pass runOn(LocalDate today, String horizon) {
			this.lastHorizon = horizon;
			return new Pass(List.of(), 0, horizon, "ok");
		}
	}

	@Test
	@DisplayName("a pass that found nothing still counts as fired, and says so rather than going quiet")
	void nothingToSay() {
		CountingDigest digest = new CountingDigest(List.of());
		CapturingDelivery delivery = new CapturingDelivery();

		assertThat(schedule(digest, delivery,
				settings(true, List.of(LocalTime.of(7, 30)), List.of(DayOfWeek.MONDAY)))
				.runIfDue(at("2026-08-10", 7, 30, 0))).isTrue();

		// No cards, but not silence: an unannounced empty slot is indistinguishable from a bot
		// that never ran, and the candidate count is what tells the two apart.
		assertThat(delivery.delivered).isEmpty();
		assertThat(delivery.announcedNothing).containsExactly("today/1");
	}
}
