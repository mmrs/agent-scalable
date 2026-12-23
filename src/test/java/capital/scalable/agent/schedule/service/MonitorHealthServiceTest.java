package capital.scalable.agent.schedule.service;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The alarm announces transitions, not states.
 *
 * <p>Written against the arithmetic that makes the naive version useless: a dead session fails
 * every cycle, so one message per failure is roughly 1,440 a day.
 *
 * <p>Volume is not a cosmetic problem here — it teaches the reader to dismiss the alert, and the
 * next one to arrive is a real price crossing.
 */
class MonitorHealthServiceTest {

	@Nested
	@DisplayName("a continuing outage stays quiet")
	class Silence {

		@Test
		@DisplayName("the first failure speaks and the rest do not")
		void onlyTheFirstFailureAnnounces() {
			MonitorHealthService health = new MonitorHealthService();

			assertThat(health.observeFailure("session expired")).isPresent();
			for (int i = 0; i < 500; i++) {
				assertThat(health.observeFailure("session expired"))
						.as("failure %d re-announced an outage already reported", i)
						.isEmpty();
			}
		}

		@Test
		@DisplayName("a changed reason is still the same outage")
		void aDifferentReasonDoesNotReAnnounce() {
			// A flapping error message must not become a way around the silence.
			MonitorHealthService health = new MonitorHealthService();
			health.observeFailure("session expired");

			assertThat(health.observeFailure("connection refused")).isEmpty();
		}
	}

	@Nested
	@DisplayName("recovery")
	class Recovery {

		@Test
		@DisplayName("is announced, so silence does not read as still-broken")
		void recoveryIsAnnounced() {
			MonitorHealthService health = new MonitorHealthService();
			health.observeFailure("session expired");

			Optional<String> message = health.observeSuccess();

			assertThat(message).isPresent();
			assertThat(message.get()).contains("RECOVERED").contains("session expired");
		}

		@Test
		@DisplayName("says nothing when nothing was wrong")
		void healthySuccessIsSilent() {
			assertThat(new MonitorHealthService().observeSuccess()).isEmpty();
		}

		@Test
		@DisplayName("only the first success announces")
		void repeatedSuccessIsSilent() {
			MonitorHealthService health = new MonitorHealthService();
			health.observeFailure("session expired");
			health.observeSuccess();

			assertThat(health.observeSuccess()).isEmpty();
		}

		@Test
		@DisplayName("a second outage after recovery is announced again")
		void aNewOutageAnnouncesAgain() {
			// Latching permanently would silence every future outage after the first.
			MonitorHealthService health = new MonitorHealthService();
			health.observeFailure("first");
			health.observeSuccess();

			assertThat(health.observeFailure("second")).isPresent();
		}
	}

	@Test
	@DisplayName("a missing reason still produces a usable message")
	void missingReasonIsHandled() {
		// Exceptions frequently carry a null message; the alarm must not report "null".
		Optional<String> message = new MonitorHealthService().observeFailure(null);

		assertThat(message).isPresent();
		assertThat(message.get()).doesNotContain("null").contains("no detail given");
	}

	@Test
	@DisplayName("the message says monitoring stopped, not merely that an error occurred")
	void theMessageSaysWhatItMeans() {
		// "Monitor cycle failed" is what the log already said for days without anyone acting on
		// it. The alert has to state the consequence: nothing is being watched.
		Optional<String> message = new MonitorHealthService().observeFailure("boom");

		assertThat(message.get()).contains("no holding is being watched");
	}

	@Test
	@DisplayName("an outage notice that reached nobody is owed again, and earns no recovery message")
	void undeliveredNoticeIsOwedAgain() {
		MonitorHealthService health = new MonitorHealthService();
		health.observeFailure("network");
		health.downNotDelivered();

		assertThat(health.observeSuccess()).isEmpty();
		assertThat(health.observeFailure("session expired")).isPresent();
	}

	@Test
	@DisplayName("a recovery notice that reached nobody is said again, through an outage nobody was told of")
	void anUndeliveredRecoveryIsOwedAgain() {
		MonitorHealthService health = new MonitorHealthService();
		health.observeFailure("network");
		String recovered = health.observeSuccess().orElseThrow();
		health.recoveryNotDelivered(recovered);

		health.observeFailure("network");
		health.downNotDelivered();
		assertThat(health.observeSuccess()).contains(recovered);
		assertThat(health.observeSuccess()).isEmpty();
	}
}
