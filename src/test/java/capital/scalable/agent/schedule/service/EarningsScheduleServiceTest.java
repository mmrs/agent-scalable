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
import java.util.Objects;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.config.EarningsReactionProperties;
import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.market.service.EarningsCalendarSweepService;
import capital.scalable.agent.reports.model.EarningsReactionReport;
import capital.scalable.agent.reports.service.EarningsReactionService;
import capital.scalable.agent.schedule.model.EarningsHit;
import capital.scalable.agent.schedule.model.EarningsReaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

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

		/** Every message in order: "reactions", "cards" or "none", so placement is asserted. */
		private final List<String> order = new ArrayList<>();

		private final List<EarningsReaction> reactions = new ArrayList<>();

		CapturingDelivery() {
			super(null, null, null, "chat", "EUR", null);
		}

		@Override
		public Result deliverEarnings(List<EarningsHit> hits) {
			this.order.add("cards");
			this.delivered.addAll(hits);
			return new Result(hits.size(), 0);
		}

		@Override
		public Result deliverNoEarnings(String horizon, int candidates, int small) {
			this.order.add("none");
			this.announcedNothing.add(horizon + "/" + candidates);
			return new Result(1, 0);
		}

		@Override
		public Result deliverEarningsReactions(List<EarningsReaction> closed) {
			this.order.add("reactions");
			this.reactions.addAll(closed);
			return new Result(1, 0);
		}
	}

	/** Reaction windows the test dictates, recording which window lengths were asked for. */
	private static class StubReactions extends EarningsReactionService {

		private final List<EarningsReactionService.Closed> closed;

		private final List<List<Integer>> asked = new ArrayList<>();

		StubReactions(List<EarningsReactionService.Closed> closed) {
			super(null, null, null, null, null, null, null);
			this.closed = closed;
		}

		@Override
		public List<Closed> closedAtLastClose(List<Integer> windowDays) {
			this.asked.add(windowDays);
			return this.closed;
		}
	}

	private static EarningsReactionService.Closed closed(boolean held, int days, String percent) {
		EarningsReactionReport.Window window = new EarningsReactionReport.Window(days,
				LocalDate.of(2026, 8, 7), EarningsReactionReport.State.MEASURED,
				new BigDecimal(percent));
		EarningsReactionReport.Event event = new EarningsReactionReport.Event("US1", "NVIDIA Corp",
				"NVDA", held ? EarningsReactionReport.Tag.HELD : EarningsReactionReport.Tag.WATCHED,
				LocalDate.of(2026, 8, 5), ReportTime.AFTER_CLOSE, LocalDate.of(2026, 8, 4),
				new BigDecimal("100"), LocalDate.of(2026, 8, 6), 2, null, null,
				EarningsReactionReport.EpsCheck.NOT_CHECKED,
				List.of(window), null);
		return new EarningsReactionService.Closed(event, window);
	}

	private static final EarningsReactionProperties REACTION_SETTINGS =
			new EarningsReactionProperties(List.of(1, 5, 10, 20, 30, 90), 30, List.of(1, 5),
					Duration.ofDays(7), new BigDecimal("3"), 2);

	/** A digest whose result the test dictates, counting how often it was asked. */
	private static final class CountingDigest extends EarningsDigestService {

		private int passes;

		private boolean evaluated = true;

		private final List<EarningsHit> hits;

		private List<EarningsHit> yesterday = List.of();

		CountingDigest(List<EarningsHit> hits) {
			super(null, null, null, null, null);
			this.hits = hits;
		}

		private int failuresToThrow;

		@Override
		public List<EarningsHit> reportedSince(LocalDate today) {
			return this.yesterday;
		}

		@Override
		public Pass run(LocalDate today, LocalTime now) {
			this.passes++;
			if (this.failuresToThrow > 0) {
				this.failuresToThrow--;
				throw new IllegalStateException("snapshot unavailable");
			}
			return this.evaluated ? new Pass(this.hits, 1, "today", "ok")
					: new Pass(List.of(), 0, "today", "the stored earnings calendar has not been "
							+ "swept yet", false);
		}
	}

	/**
	 * A near refresh that records when it ran, so the ordering can be asserted rather than assumed.
	 *
	 * <p>Ordering is the whole reason it lives inside the pass: it exists to make what the pass
	 * then reads current, and running it afterwards would be indistinguishable from not running it.
	 */
	private static final class RecordingCalendar extends EarningsCalendarSweepService {

		private int refreshes;

		private boolean refreshedBeforeThePass;

		private final CountingDigest digest;

		private RuntimeException failure;

		RecordingCalendar(CountingDigest digest) {
			super(null, null, null, null, null, null, null);
			this.digest = digest;
		}

		@Override
		public Swept refreshNear() {
			this.refreshes++;
			this.refreshedBeforeThePass = this.digest.passes == 0;
			if (Objects.nonNull(this.failure)) {
				throw this.failure;
			}
			return new Swept(2, 2, List.of(), List.of(), List.of(), "ok", null, List.of());
		}
	}

	private static EarningsHit hit() {
		return new EarningsHit("US1", "Apple Inc", "AAPL", "today", false, false,
				new BigDecimal("1.0"), null, null, 1, null, null, null, null, true);
	}

	private static EarningsProperties settings(boolean enabled, List<LocalTime> times,
			List<DayOfWeek> days) {
		return new EarningsProperties(enabled, times, days, LocalTime.of(23, 45),
				BigDecimal.ZERO, true, true,
				new EarningsProperties.CalendarProperties(Duration.ofDays(90),
						Duration.ofDays(1825), Duration.ofDays(7), Duration.ofHours(24),
						Duration.ofHours(36), Duration.ofDays(45),
						Duration.ofDays(75), Duration.ofDays(120)));
	}

	private static EarningsScheduleService schedule(CountingDigest digest, CapturingDelivery delivery,
			EarningsProperties settings) {
		return schedule(digest, delivery, new RecordingCalendar(digest), settings);
	}

	private static EarningsScheduleService schedule(CountingDigest digest, CapturingDelivery delivery,
			RecordingCalendar calendar, EarningsProperties settings) {
		return schedule(digest, delivery, calendar, settings, new StubReactions(List.of()));
	}

	private static EarningsScheduleService schedule(CountingDigest digest, CapturingDelivery delivery,
			RecordingCalendar calendar, EarningsProperties settings, StubReactions reactions) {
		return new EarningsScheduleService(digest, calendar, delivery, settings, reactions,
				REACTION_SETTINGS, Clock.systemUTC(), BERLIN);
	}

	private static final List<LocalTime> THREE_SLOTS =
			List.of(LocalTime.of(7, 30), LocalTime.of(15, 15), LocalTime.of(22, 45));

	@Test
	@DisplayName("the first slot sends the reaction block before the cards, asking only for 1 and 5 days")
	void reactionBlockInTheFirstSlot() {
		CountingDigest digest = new CountingDigest(List.of(hit()));
		CapturingDelivery delivery = new CapturingDelivery();
		StubReactions reactions = new StubReactions(List.of(closed(true, 1, "5.7")));

		schedule(digest, delivery, new RecordingCalendar(digest),
				settings(true, THREE_SLOTS, List.of(DayOfWeek.MONDAY)), reactions)
				.runIfDue(at("2026-08-10", 7, 30, 0));

		assertThat(delivery.order).containsExactly("reactions", "cards");
		assertThat(delivery.reactions).singleElement().satisfies(reaction -> {
			assertThat(reaction.held()).isTrue();
			assertThat(reaction.days()).isEqualTo(1);
			assertThat(reaction.percent()).isEqualByComparingTo("5.7");
		});
		assertThat(reactions.asked).containsExactly(List.of(1, 5));
	}

	@Test
	@DisplayName("later slots never carry the block")
	void laterSlotsCarryNoBlock() {
		CountingDigest digest = new CountingDigest(List.of(hit()));
		CapturingDelivery delivery = new CapturingDelivery();
		StubReactions reactions = new StubReactions(List.of(closed(true, 1, "5.7")));
		EarningsScheduleService schedule = schedule(digest, delivery, new RecordingCalendar(digest),
				settings(true, THREE_SLOTS, List.of(DayOfWeek.MONDAY)), reactions);

		schedule.runIfDue(at("2026-08-10", 15, 15, 0));
		schedule.runIfDue(at("2026-08-10", 22, 45, 0));

		assertThat(delivery.order).containsExactly("cards", "cards");
		assertThat(reactions.asked).isEmpty();
	}

	@Test
	@DisplayName("a quiet morning sends no block, and the cards go out as before")
	void quietMorningSendsNoBlock() {
		CountingDigest digest = new CountingDigest(List.of());
		CapturingDelivery delivery = new CapturingDelivery();

		schedule(digest, delivery, new RecordingCalendar(digest),
				settings(true, THREE_SLOTS, List.of(DayOfWeek.MONDAY)), new StubReactions(List.of()))
				.runIfDue(at("2026-08-10", 7, 30, 0));

		assertThat(delivery.order).containsExactly("none");
	}

	@Test
	@DisplayName("a failing reaction read costs the cards nothing")
	void reactionFailureCostsNothing() {
		CountingDigest digest = new CountingDigest(List.of(hit()));
		CapturingDelivery delivery = new CapturingDelivery();
		StubReactions broken = new StubReactions(List.of()) {
			@Override
			public List<Closed> closedAtLastClose(List<Integer> windowDays) {
				throw new IllegalStateException("database unreachable");
			}
		};

		schedule(digest, delivery, new RecordingCalendar(digest),
				settings(true, THREE_SLOTS, List.of(DayOfWeek.MONDAY)), broken)
				.runIfDue(at("2026-08-10", 7, 30, 0));

		assertThat(delivery.order).containsExactly("cards");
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
	@DisplayName("a transient failure gives the slot back, so the next tick retries it")
	void aFailedSlotIsRetried() {
		CountingDigest digest = new CountingDigest(List.of(hit()));
		digest.failuresToThrow = 1;
		CapturingDelivery delivery = new CapturingDelivery();
		EarningsScheduleService schedule = schedule(digest, delivery,
				settings(true, List.of(LocalTime.of(7, 30)), List.of(DayOfWeek.MONDAY)));

		// The 07:30 pass throws — consumed-before-run, this lost the whole day's digest to one
		// transient snapshot failure, indistinguishable on the phone from a quiet day.
		assertThatExceptionOfType(IllegalStateException.class)
				.isThrownBy(() -> schedule.runIfDue(at("2026-08-10", 7, 30, 0)));

		assertThat(schedule.runIfDue(at("2026-08-10", 7, 31, 0)))
				.as("the slot was handed back, so the next minute retries it").isTrue();
		assertThat(digest.passes).isEqualTo(2);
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
		// A late tick is fine; a replayed one is not. A process starting at 09:00 has no claim on
		// the 07:30 slot it was not alive for.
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
					List.of(DayOfWeek.MONDAY), LocalTime.of(23, 45),
					BigDecimal.ZERO, true, true,
					new EarningsProperties.CalendarProperties(Duration.ofDays(90),
						Duration.ofDays(1825), Duration.ofDays(7), Duration.ofHours(24),
						Duration.ofHours(36), Duration.ofDays(45),
						Duration.ofDays(75), Duration.ofDays(120))), null);
		}

		@Override
		public Pass runOn(LocalDate today, String horizon) {
			this.lastHorizon = horizon;
			return new Pass(List.of(), 0, horizon, "ok");
		}
	}

	@Test
	@DisplayName("names that reported the day before are carded in the first slot only")
	void yesterdayCardedInFirstSlotOnly() {
		CountingDigest digest = new CountingDigest(List.of());
		digest.yesterday = List.of(hit());
		CapturingDelivery delivery = new CapturingDelivery();
		EarningsScheduleService schedule = schedule(digest, delivery,
				settings(true, List.of(LocalTime.of(7, 30), LocalTime.of(15, 15)),
						List.of(DayOfWeek.MONDAY)));

		schedule.runIfDue(at("2026-08-10", 7, 30, 0));
		assertThat(delivery.delivered).hasSize(1);

		schedule.runIfDue(at("2026-08-10", 15, 15, 0));
		assertThat(delivery.delivered).hasSize(1);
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

	@Nested
	@DisplayName("the near refresh runs inside the pass")
	class NearRefresh {

		@Test
		@DisplayName("it runs before the digest reads the store, not after")
		void refreshesBeforeThePass() {
			// Ordering is the point. Afterwards would be indistinguishable from never, and the
			// digest would lose its ability to card the same company pending then reported.
			CountingDigest digest = new CountingDigest(List.of(hit()));
			RecordingCalendar calendar = new RecordingCalendar(digest);
			CapturingDelivery delivery = new CapturingDelivery();

			assertThat(schedule(digest, delivery, calendar,
					settings(true, List.of(LocalTime.of(15, 15)), List.of(DayOfWeek.TUESDAY)))
					.runIfDue(at("2026-08-18", 15, 15, 0))).isTrue();

			assertThat(calendar.refreshes).isEqualTo(1);
			assertThat(calendar.refreshedBeforeThePass)
					.as("the refresh must precede the pass that reads what it wrote")
					.isTrue();
		}

		@Test
		@DisplayName("a failed refresh still lets the digest go out")
		void failedRefreshStillDelivers() {
			// A slightly stale card is worth more than no card: the entries the pass reads were
			// already stored by the last full sweep, so the pass is degraded, not broken.
			CountingDigest digest = new CountingDigest(List.of(hit()));
			RecordingCalendar calendar = new RecordingCalendar(digest);
			calendar.failure = new IllegalStateException("provider down");
			CapturingDelivery delivery = new CapturingDelivery();

			assertThat(schedule(digest, delivery, calendar,
					settings(true, List.of(LocalTime.of(15, 15)), List.of(DayOfWeek.TUESDAY)))
					.runIfDue(at("2026-08-18", 15, 15, 0))).isTrue();

			assertThat(digest.passes).isEqualTo(1);
			assertThat(delivery.delivered).isNotEmpty();
		}

		@Test
		@DisplayName("a slot that does not fire refreshes nothing")
		void noSlotNoRefresh() {
			// The refresh is a step of the pass, so it must not run on ticks that fire nothing —
			// otherwise it would quietly become a per-minute schedule of its own.
			CountingDigest digest = new CountingDigest(List.of(hit()));
			RecordingCalendar calendar = new RecordingCalendar(digest);

			assertThat(schedule(digest, new CapturingDelivery(), calendar,
					settings(true, List.of(LocalTime.of(15, 15)), List.of(DayOfWeek.TUESDAY)))
					.runIfDue(at("2026-08-18", 9, 0, 0))).isFalse();

			assertThat(calendar.refreshes).isZero();
		}
	}

	@Test
	@DisplayName("a pass that could not look delivers nothing, rather than \"no earnings\"")
	void unevaluatedPassDeliversNothing() {
		// A restart at 07:29 leaves the boot sweep still running when the 07:30 slot fires.
		// Announcing that empty calendar as an empty day is a false negative to the user's phone
		// on a morning something actually reports.
		CountingDigest digest = new CountingDigest(List.of());
		digest.evaluated = false;
		CapturingDelivery delivery = new CapturingDelivery();

		assertThat(schedule(digest, delivery,
				settings(true, List.of(LocalTime.of(7, 30)), List.of(DayOfWeek.MONDAY)))
				.runIfDue(at("2026-08-10", 7, 30, 0))).isTrue();

		assertThat(digest.passes).isEqualTo(1);
		assertThat(delivery.announcedNothing)
				.as("\"No earnings today\" is a claim about the day, and this pass could not look")
				.isEmpty();
		assertThat(delivery.delivered).isEmpty();
	}

	@Test
	@DisplayName("an evaluated empty pass still announces, as it always did")
	void evaluatedEmptyPassStillAnnounces() {
		// The guard must not swallow the ordinary case: a swept calendar with nothing scheduled is
		// a real answer and the user expects to hear it.
		CountingDigest digest = new CountingDigest(List.of());
		CapturingDelivery delivery = new CapturingDelivery();

		schedule(digest, delivery,
				settings(true, List.of(LocalTime.of(7, 30)), List.of(DayOfWeek.MONDAY)))
				.runIfDue(at("2026-08-10", 7, 30, 0));

		assertThat(delivery.announcedNothing).hasSize(1);
	}
}
