package capital.scalable.agent.chat.service;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Consolidating three processes into one made a poller crash able to take the monitor with it.
 * These tests are about that new risk, not about chat.
 */
class PollerSupervisorServiceTest {

	private PollerSupervisorService supervisor() {
		return new PollerSupervisorService(Duration.ofSeconds(1), Duration.ofMinutes(5));
	}

	@Nested
	@DisplayName("containment")
	class Containment {

		@Test
		@DisplayName("an exception in a cycle does not escape")
		void exceptionIsContained() throws Exception {
			PollerSupervisorService supervisor = supervisor();

			assertThat(supervisor.runOnce(() -> {
				throw new IllegalStateException("telegram unreachable");
			})).isFalse();
			assertThat(supervisor.health().failures()).isEqualTo(1);
		}

		@Test
		@DisplayName("an Error does not escape either — it would kill the shared thread")
		void errorIsContained() {
			// Exception alone would let an Error end the thread that also runs scheduled cycles.
			PollerSupervisorService supervisor = supervisor();

			assertThatCode(() -> supervisor.runOnce(() -> {
				throw new StackOverflowError("deep");
			})).doesNotThrowAnyException();
		}

		@Test
		@DisplayName("the loop keeps running after a failure")
		void loopSurvives() throws Exception {
			PollerSupervisorService supervisor = supervisor();
			AtomicInteger ran = new AtomicInteger();

			for (int i = 0; i < 5; i++) {
				int attempt = i;
				supervisor.runOnce(() -> {
					ran.incrementAndGet();
					if (attempt % 2 == 0) {
						throw new IllegalStateException("flaky");
					}
				});
			}

			assertThat(ran.get()).isEqualTo(5);
			assertThat(supervisor.health().cycles()).isEqualTo(2);
			assertThat(supervisor.health().failures()).isEqualTo(3);
		}
	}

	@Nested
	@DisplayName("shutdown")
	class Shutdown {

		@Test
		@DisplayName("interruption is honoured rather than absorbed")
		void interruptionPropagates() {
			// A caught interrupt would make the process unstoppable.
			PollerSupervisorService supervisor = supervisor();

			assertThatExceptionOfType(InterruptedException.class).isThrownBy(() ->
					supervisor.runOnce(() -> {
						throw new InterruptedException("stopping");
					}));
		}

		@Test
		@DisplayName("the interrupt flag is restored for the caller")
		void interruptFlagRestored() {
			// The interrupt must be rethrown *and* the flag restored. Asserting inside a bare catch
			// proved neither when nothing was thrown — a supervisor that swallowed the interrupt
			// entirely would have passed.
			PollerSupervisorService supervisor = supervisor();
			try {
				assertThatExceptionOfType(InterruptedException.class)
						.isThrownBy(() -> supervisor.runOnce(() -> {
							throw new InterruptedException("stopping");
						}));
				assertThat(Thread.currentThread().isInterrupted())
						.as("the flag must be restored for the caller to see")
						.isTrue();
			}
			finally {
				Thread.interrupted();   // clear it so later tests are unaffected
			}
		}
	}

	@Nested
	@DisplayName("backoff")
	class Backoff {

		@Test
		@DisplayName("a healthy poller does not wait")
		void healthyDoesNotWait() throws Exception {
			PollerSupervisorService supervisor = supervisor();
			supervisor.runOnce(() -> {
			});

			assertThat(supervisor.backoff()).isZero();
		}

		@Test
		@DisplayName("consecutive failures back off further each time")
		void backoffGrows() throws Exception {
			PollerSupervisorService supervisor = supervisor();

			supervisor.runOnce(() -> {
				throw new IllegalStateException("down");
			});
			Duration first = supervisor.backoff();
			supervisor.runOnce(() -> {
				throw new IllegalStateException("down");
			});

			assertThat(supervisor.backoff()).isGreaterThan(first);
		}

		@Test
		@DisplayName("backoff is capped, so a long outage does not overflow or wait forever")
		void backoffIsCapped() throws Exception {
			PollerSupervisorService supervisor = supervisor();
			for (int i = 0; i < 200; i++) {
				supervisor.runOnce(() -> {
					throw new IllegalStateException("down");
				});
			}

			assertThat(supervisor.backoff()).isEqualTo(Duration.ofMinutes(5));
			assertThat(supervisor.backoff()).isPositive();
		}

		/**
		 * The base this asserts on is the configured one. At one second the doubling cannot overflow
		 * a Duration at all, so the cap above proved nothing about production, where five seconds
		 * threw on the 62nd consecutive failure and took the poll thread with it.
		 */
		@Test
		@DisplayName("the configured base survives an outage long past the cap")
		void backoffDoesNotOverflowAtTheConfiguredBase() throws Exception {
			PollerSupervisorService supervisor =
					new PollerSupervisorService(Duration.ofSeconds(5), Duration.ofMinutes(5));
			for (int i = 0; i < 200; i++) {
				supervisor.runOnce(() -> {
					throw new IllegalStateException("down");
				});
				assertThat(supervisor.backoff()).isLessThanOrEqualTo(Duration.ofMinutes(5));
			}

			assertThat(supervisor.backoff()).isEqualTo(Duration.ofMinutes(5));
		}

		@Test
		@DisplayName("one success resets the backoff completely")
		void successResets() throws Exception {
			PollerSupervisorService supervisor = supervisor();
			for (int i = 0; i < 4; i++) {
				supervisor.runOnce(() -> {
					throw new IllegalStateException("down");
				});
			}
			supervisor.runOnce(() -> {
			});

			assertThat(supervisor.backoff()).isZero();
			assertThat(supervisor.health().isHealthy()).isTrue();
			assertThat(supervisor.health().lastError()).isNull();
		}
	}

	@Test
	@DisplayName("health names the last failure, so an outage is diagnosable")
	void healthNamesTheFailure() throws Exception {
		PollerSupervisorService supervisor = supervisor();
		supervisor.runOnce(() -> {
			throw new IllegalStateException("telegram unreachable");
		});

		assertThat(supervisor.health().lastError()).contains("telegram unreachable");
		assertThat(supervisor.health().isHealthy()).isFalse();
	}
}
