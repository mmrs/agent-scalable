package capital.scalable.agent.schedule;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.schedule.service.MonitorCycleService;
import capital.scalable.agent.schedule.service.MonitorScheduleService;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The alarm is only cleared by a cycle that actually ran.
 *
 * <p>The trap this exists for: a skipped cycle returns normally, so the obvious wiring — announce
 * recovery whenever no exception was thrown — clears the alarm on the first weekend tick.
 *
 * <p>A session that died on Friday would be reported as recovered on Saturday morning while still
 * dead, and the user would be told the opposite of the truth.
 *
 * <p>It is the same mistake as recording a skipped cycle as a completed one, which this port also
 * made: treating "the code got to the end" as "the work happened".
 */
class MonitorScheduleAlarmTest {

	/** Captures messages instead of sending them; no Telegram client is ever constructed. */
	private static final class CapturingDelivery extends AlertDeliveryService {

		private final List<String> messages = new ArrayList<>();

		CapturingDelivery() {
			super(null, null, null, "chat", "EUR", null);
		}

		@Override
		public Result notifyOperational(String message) {
			this.messages.add(message);
			return new Result(1, 0);
		}
	}

	/** A schedule whose cycle outcome is dictated by the test. */
	private static final class ScriptedSchedule extends MonitorScheduleService {

		private final List<Object> script = new ArrayList<>();

		private int step;

		ScriptedSchedule(AlertDeliveryService delivery) {
			super(null, null, null, delivery, Clock.systemUTC(),
					new RateLimitBreakerService(Duration.ZERO, Clock.systemUTC()));
		}

		ScriptedSchedule then(Object outcomeOrFailure) {
			this.script.add(outcomeOrFailure);
			return this;
		}

		@Override
		public MonitorCycleService.Outcome runOnce(boolean force) {
			Object next = this.script.get(this.step++);
			if (next instanceof RuntimeException failure) {
				throw failure;
			}
			return (MonitorCycleService.Outcome) next;
		}
	}

	private static MonitorCycleService.Outcome ran() {
		return new MonitorCycleService.Outcome(true, "within market hours", 3, 0, 0, 0, 0);
	}

	private static MonitorCycleService.Outcome skipped() {
		return new MonitorCycleService.Outcome(false, "sat is not a trading day", 0, 0, 0, 0, 0);
	}

	@Test
	@DisplayName("a weekend skip does not clear an outage")
	void skippedCycleDoesNotAnnounceRecovery() {
		CapturingDelivery delivery = new CapturingDelivery();
		ScriptedSchedule schedule = new ScriptedSchedule(delivery)
				.then(new IllegalStateException("session expired"))
				.then(skipped())
				.then(skipped());

		schedule.runScheduledCycle();
		schedule.runScheduledCycle();
		schedule.runScheduledCycle();

		assertThat(delivery.messages).hasSize(1);
		assertThat(delivery.messages.get(0)).contains("MONITOR DOWN");
	}

	@Test
	@DisplayName("a cycle that really ran clears it")
	void aRealCycleAnnouncesRecovery() {
		CapturingDelivery delivery = new CapturingDelivery();
		ScriptedSchedule schedule = new ScriptedSchedule(delivery)
				.then(new IllegalStateException("session expired"))
				.then(skipped())
				.then(ran());

		schedule.runScheduledCycle();
		schedule.runScheduledCycle();
		schedule.runScheduledCycle();

		assertThat(delivery.messages).hasSize(2);
		assertThat(delivery.messages.get(1)).contains("MONITOR RECOVERED");
	}

	@Test
	@DisplayName("a long outage sends one message, not one per cycle")
	void aLongOutageIsAnnouncedOnce() {
		// The arithmetic that matters: at a one-minute interval this is a day of failures.
		CapturingDelivery delivery = new CapturingDelivery();
		ScriptedSchedule schedule = new ScriptedSchedule(delivery);
		for (int i = 0; i < 1440; i++) {
			schedule.then(new IllegalStateException("session expired"));
		}

		for (int i = 0; i < 1440; i++) {
			schedule.runScheduledCycle();
		}

		assertThat(delivery.messages).hasSize(1);
	}

	@Test
	@DisplayName("a healthy schedule says nothing at all")
	void healthyScheduleIsSilent() {
		// The alarm must not become a heartbeat; silence is still the normal state.
		CapturingDelivery delivery = new CapturingDelivery();
		ScriptedSchedule schedule = new ScriptedSchedule(delivery)
				.then(ran()).then(skipped()).then(ran());

		schedule.runScheduledCycle();
		schedule.runScheduledCycle();
		schedule.runScheduledCycle();

		assertThat(delivery.messages).isEmpty();
	}
}
