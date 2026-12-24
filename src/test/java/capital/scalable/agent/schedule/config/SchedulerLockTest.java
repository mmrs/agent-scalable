package capital.scalable.agent.schedule.config;

import java.time.Duration;
import java.util.Optional;

import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.SimpleLock;
import net.javacrumbs.shedlock.provider.mongo.MongoLockProvider;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;

import static java.time.Instant.now;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The exclusivity claim behind every {@code @SchedulerLock}, verified against a real
 * database: a held lock refuses a second runner, and an expired one frees the schedule.
 *
 * <p>If this fails, two instances sharing the database can run the same tick at once —
 * the exact state the lock exists to make impossible.
 */
class SchedulerLockTest {

	private static MongoTestSupport.Handle mongo;

	private static MongoLockProvider provider;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo("agent-scalable-shedlock-test");
		provider = new MongoLockProvider(mongo.template().getDb());
	}

	@AfterAll
	static void close() {
		mongo.emptyDatabase();
		mongo.close();
	}

	@Test
	@DisplayName("a held lock skips the second runner; release frees it")
	void heldLockSkipsTheSecondRunner() {
		LockConfiguration tick = lockFor("monitor-cycle", Duration.ofMinutes(15));

		Optional<SimpleLock> first = provider.lock(tick);
		assertThat(first).as("an uncontested lock is granted").isPresent();
		assertThat(provider.lock(tick)).as("a held lock refuses the second runner").isEmpty();

		first.orElseThrow().unlock();
		Optional<SimpleLock> after = provider.lock(lockFor("monitor-cycle", Duration.ofMinutes(15)));
		assertThat(after).as("a released lock is grantable again").isPresent();
		after.orElseThrow().unlock();
	}

	@Test
	@DisplayName("an expired lock frees itself — a crashed holder cannot wedge the schedule")
	void expiredLockFrees() throws InterruptedException {
		// Never unlocked, as a crashed holder would leave it. Expiry is the only way out.
		Optional<SimpleLock> crashed = provider.lock(lockFor("trade-history-sync",
				Duration.ofMillis(200)));
		assertThat(crashed).isPresent();

		Thread.sleep(400);

		Optional<SimpleLock> next = provider.lock(lockFor("trade-history-sync",
				Duration.ofMinutes(15)));
		assertThat(next).as("the expired lock no longer blocks the tick").isPresent();
		next.orElseThrow().unlock();
	}

	private static LockConfiguration lockFor(String name, Duration atMost) {
		return new LockConfiguration(now(), name, atMost, Duration.ZERO);
	}
}
