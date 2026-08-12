package capital.scalable.agent.schedule;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.schedule.service.MonitorScheduleService;

import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Design D1 claims Spring's scheduler cannot overlap runs, and therefore that
 * {@code lockfile.py} — which exists solely to stop two monitor cycles colliding — does not need
 * porting. That is a claim about a framework's behaviour, so it is verified rather than trusted.
 *
 * <p>If this test ever fails, the lockfile must come back: two cycles both loading and saving
 * alert state would lose one another's writes, and the later save would silently win.
 */
class NoOverlapTest {

	@Test
	@DisplayName("a single-threaded scheduler never runs two cycles at once")
	void cyclesNeverOverlap() throws Exception {
		ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskSchedulerBuilder()
				.poolSize(1)
				.build();
		scheduler.initialize();

		AtomicBoolean inside = new AtomicBoolean(false);
		AtomicBoolean overlapped = new AtomicBoolean(false);
		AtomicInteger completed = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(6);

		try {
			scheduler.scheduleAtFixedRate(() -> {
				if (!inside.compareAndSet(false, true)) {
					overlapped.set(true);      // another cycle was already running
				}
				try {
					// Deliberately slower than the interval: the trigger fires while this runs.
					Thread.sleep(40);
					completed.incrementAndGet();
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				finally {
					inside.set(false);
					done.countDown();
				}
			}, Duration.ofMillis(10));

			assertThat(done.await(10, TimeUnit.SECONDS))
					.as("cycles should keep running").isTrue();
		}
		finally {
			scheduler.shutdown();
		}

		// The cycle takes four times the interval, so an overlapping scheduler would have been
		// caught many times over.
		assertThat(overlapped).as("two cycles ran concurrently — the lockfile is still needed")
				.isFalse();
		assertThat(completed.get()).isGreaterThanOrEqualTo(6);
	}

	@Test
	@DisplayName("the same task stays serial even on a multi-threaded pool")
	void sameTaskIsSerialRegardlessOfPoolSize() throws Exception {
		// Written first as the opposite claim, and it failed: a 4-thread pool did not overlap
		// either. The guarantee is not pool size but scheduleAtFixedRate's own contract — an
		// execution that overruns its period delays the next one rather than running beside it.
		// That is stronger than D1 originally stated, and it holds however the pool is sized.
		ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskSchedulerBuilder()
				.poolSize(4)
				.build();
		scheduler.initialize();

		AtomicInteger concurrent = new AtomicInteger();
		AtomicBoolean overlapped = new AtomicBoolean(false);
		CountDownLatch done = new CountDownLatch(4);

		try {
			scheduler.scheduleAtFixedRate(() -> {
				if (concurrent.incrementAndGet() > 1) {
					overlapped.set(true);
				}
				try {
					Thread.sleep(40);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				finally {
					concurrent.decrementAndGet();
					done.countDown();
				}
			}, Duration.ofMillis(5));

			assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			scheduler.shutdown();
		}

		assertThat(overlapped).as("one task must never run beside itself").isFalse();
	}

	@Test
	@DisplayName("the manual entry point is serialised with the scheduled one")
	void manualTriggerIsSerialisedWithTheSchedule() throws Exception {
		// The gap the two cases above do not cover. `run_monitor_cycle` reaches `runOnce` directly
		// from an MCP host, so the scheduler's serial guarantee — which covers a task against
		// itself — says nothing about a second caller. The journal is read-modify-persist: two
		// overlapping cycles both read the same starting state and the second commit discards the
		// first, so every holding the lost cycle alerted on alerts again next time.
		//
		// Asserted structurally rather than by racing threads. `runOnce` needs real collaborators
		// to reach the body at all, and a timing test that cannot observe the critical section is
		// a test that passes whether or not the lock exists — which is what the first attempt at
		// this was.
		assertThat(Modifier.isSynchronized(
				MonitorScheduleService.class.getMethod("runOnce", boolean.class).getModifiers()))
				.as("runOnce is reachable from the MCP tool as well as the scheduler")
				.isTrue();
	}

	@Test
	@DisplayName("the scheduled entry point goes through the same lock")
	void theScheduledPathSharesTheLock() throws Exception {
		// Otherwise the two callers would serialise against different monitors and overlap anyway.
		Method scheduled = MonitorScheduleService.class.getMethod("runScheduledCycle");
		Method manual = MonitorScheduleService.class.getMethod("runOnce", boolean.class);

		assertThat(scheduled.getDeclaringClass()).isEqualTo(manual.getDeclaringClass());
		assertThat(Modifier.isStatic(manual.getModifiers()))
				.as("a static lock would serialise across unrelated instances")
				.isFalse();
	}

	@Test
	@DisplayName("two different tasks can overlap, which is why they must not share state")
	void distinctTasksCanOverlap() throws Exception {
		// The monitor and the earnings run are separate schedules. Nothing stops them running
		// at once, so any state both touch needs its own protection — the serial guarantee
		// covers a task against itself, not two tasks against each other.
		ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskSchedulerBuilder()
				.poolSize(2)
				.build();
		scheduler.initialize();

		AtomicInteger concurrent = new AtomicInteger();
		AtomicBoolean overlapped = new AtomicBoolean(false);
		CountDownLatch done = new CountDownLatch(2);

		Runnable body = () -> {
			if (concurrent.incrementAndGet() > 1) {
				overlapped.set(true);
			}
			try {
				Thread.sleep(120);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			finally {
				concurrent.decrementAndGet();
				done.countDown();
			}
		};

		try {
			scheduler.scheduleAtFixedRate(body, Duration.ofSeconds(30));
			scheduler.scheduleAtFixedRate(body, Duration.ofSeconds(30));
			assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			scheduler.shutdown();
		}

		assertThat(overlapped).as("distinct schedules should be able to run concurrently").isTrue();
	}
}
