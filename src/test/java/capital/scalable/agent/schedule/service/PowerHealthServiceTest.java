package capital.scalable.agent.schedule.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.model.PowerSource;

import static org.assertj.core.api.Assertions.assertThat;

class PowerHealthServiceTest {

	private static final Duration AFTER = Duration.ofMinutes(5);

	private static final Instant T0 = Instant.parse("2026-09-10T08:00:00Z");

	private static final PowerReading MAINS = new PowerReading(PowerSource.MAINS, 78);

	private static final PowerReading BATTERY = new PowerReading(PowerSource.BATTERY, 78);

	private static final Duration SHUTDOWN = Duration.ofMinutes(15);

	private static PowerHealthService watcher() {
		return new PowerHealthService(AFTER, SHUTDOWN);
	}

	private static Instant at(int minutes) {
		return T0.plus(Duration.ofMinutes(minutes));
	}

	@Test
	@DisplayName("nothing is said before the window has passed")
	void silentInsideTheWindow() {
		PowerHealthService health = watcher();

		assertThat(health.observe(BATTERY, T0)).isEmpty();
		assertThat(health.observe(BATTERY, at(1))).isEmpty();
		assertThat(health.observe(BATTERY, at(4))).isEmpty();
	}

	@Test
	@DisplayName("the warning fires once the window has passed, and names the charge")
	void warnsAtTheWindow() {
		PowerHealthService health = watcher();
		health.observe(BATTERY, T0);

		Optional<String> warning = health.observe(BATTERY, at(5));

		assertThat(warning).isPresent();
		assertThat(warning.get())
				.contains("ON BATTERY")
				.contains("5 minutes ago")
				.contains("78%")
				.contains("lid")
				// Both halves: the rule a reader can check against the host, and the remainder
				// they can act on.
				.contains("15 minutes after losing main power")
				.contains("about 10 minutes from now");
	}

	@Test
	@DisplayName("a changed delay applies to the outage already in progress, no restart")
	void changedDelayIsLive() {
		AtomicReference<Duration> synced = new AtomicReference<>(AFTER);
		PowerHealthService health = new PowerHealthService(synced::get, SHUTDOWN);
		health.observe(BATTERY, T0);

		synced.set(Duration.ofMinutes(2));

		assertThat(health.observe(BATTERY, at(2))).isPresent();
	}

	@Test
	@DisplayName("a host with no configured shutdown names the condition and no figure")
	void noDeadlineConfigured() {
		PowerHealthService health = new PowerHealthService(AFTER, Duration.ZERO);
		health.observe(BATTERY, T0);

		Optional<String> warning = health.observe(BATTERY, at(5));

		assertThat(warning).isPresent();
		assertThat(warning.get())
				.contains("if the lid is closed")
				// Naming no deadline beats naming a wrong one.
				.doesNotContain("from now")
				.doesNotContain("after losing main power if");
	}

	@Test
	@DisplayName("a deadline already passed is not counted down in negatives")
	void aPassedDeadlineIsNotCountedDown() {
		// The misconfiguration: warning later than the host's own delay. "in -3 minutes" is
		// what the arithmetic gives if nobody looks.
		PowerHealthService health = new PowerHealthService(Duration.ofMinutes(20), SHUTDOWN);
		health.observe(BATTERY, T0);

		Optional<String> warning = health.observe(BATTERY, at(20));

		assertThat(warning).isPresent();
		assertThat(warning.get())
				.contains("already passed")
				.doesNotContain("-");
	}

	@Test
	@DisplayName("the warning is not repeated for as long as the cable stays out")
	void warnsOnlyOnce() {
		PowerHealthService health = watcher();
		health.observe(BATTERY, T0);
		assertThat(health.observe(BATTERY, at(5))).isPresent();

		assertThat(health.observe(BATTERY, at(6))).isEmpty();
		assertThat(health.observe(BATTERY, at(60))).isEmpty();
	}

	@Test
	@DisplayName("the all-clear follows a warning that was actually sent")
	void recoveryFollowsAWarning() {
		PowerHealthService health = watcher();
		health.observe(BATTERY, T0);
		health.observe(BATTERY, at(5));

		Optional<String> restored = health.observe(MAINS, at(8));

		assertThat(restored).isPresent();
		assertThat(restored.get())
				.contains("MAIN POWER RESTORED")
				.contains("8 minutes on battery");
	}

	@Test
	@DisplayName("a short unplug nobody was warned about gets no all-clear")
	void noRecoveryWithoutAWarning() {
		PowerHealthService health = watcher();
		health.observe(BATTERY, T0);
		health.observe(BATTERY, at(2));

		assertThat(health.observe(MAINS, at(3))).isEmpty();
	}

	@Test
	@DisplayName("main power that was never lost says nothing")
	void steadyMainsIsSilent() {
		PowerHealthService health = watcher();

		assertThat(health.observe(MAINS, T0)).isEmpty();
		assertThat(health.observe(MAINS, at(99))).isEmpty();
	}

	@Test
	@DisplayName("the all-clear is said once, not on every tick after it")
	void recoveryIsSaidOnce() {
		PowerHealthService health = watcher();
		health.observe(BATTERY, T0);
		health.observe(BATTERY, at(5));
		assertThat(health.observe(MAINS, at(8))).isPresent();

		assertThat(health.observe(MAINS, at(9))).isEmpty();
	}

	@Test
	@DisplayName("a second outage is announced as its own")
	void theWatchRearms() {
		PowerHealthService health = watcher();
		health.observe(BATTERY, T0);
		health.observe(BATTERY, at(5));
		health.observe(MAINS, at(8));

		health.observe(BATTERY, at(20));
		assertThat(health.observe(BATTERY, at(24))).as("the clock restarts with the new outage")
				.isEmpty();
		assertThat(health.observe(BATTERY, at(25))).isPresent();
	}

	@Test
	@DisplayName("an unreadable source neither warns nor answers a warning already sent")
	void unknownIsNotAReading() {
		PowerHealthService health = watcher();
		health.observe(BATTERY, T0);
		health.observe(BATTERY, at(5));

		// The trap: treating UNKNOWN as main power would push an all-clear for a machine still
		// unplugged, and clear the state that owes the real one.
		assertThat(health.observe(PowerReading.unknown(), at(6))).isEmpty();
		assertThat(health.observe(MAINS, at(7))).as("the real recovery still lands").isPresent();
	}

	@Test
	@DisplayName("an outage first seen mid-window is timed from when it was seen")
	void timedFromFirstObservation() {
		// The service polls; it cannot know the cable came out before the first battery reading.
		PowerHealthService health = watcher();

		assertThat(health.observe(BATTERY, at(10))).isEmpty();
		assertThat(health.observe(BATTERY, at(14))).isEmpty();
		assertThat(health.observe(BATTERY, at(15))).isPresent();
	}

	@Test
	@DisplayName("an all-clear that reached nobody is said again, through an outage nobody was told of")
	void anUndeliveredAllClearIsOwedAgain() {
		Instant now = Instant.parse("2026-12-23T08:00:00Z");
		PowerReading battery = new PowerReading(PowerSource.BATTERY, 70);
		PowerReading mains = new PowerReading(PowerSource.MAINS, 70);
		PowerHealthService health = new PowerHealthService(Duration.ZERO, Duration.ofMinutes(15));
		health.observe(battery, now);

		String allClear = health.observe(mains, now).orElseThrow();
		health.allClearNotDelivered(allClear);
		assertThat(health.observe(mains, now)).contains(allClear);
		assertThat(health.observe(mains, now)).as("delivered").isEmpty();

		health.allClearNotDelivered(allClear);
		health.observe(battery, now);
		health.warningNotDelivered();
		assertThat(health.observe(mains, now)).as("the last word was the first warning").contains(allClear);
	}
}
