package capital.scalable.agent.mcp;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.CachedSessionModeService;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.SessionTerminatorService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ending the session forgets the remembered session mode.
 *
 * <p>The mode is cached for five minutes so a one-minute cycle does not spend a second broker call
 * re-answering a question that changes only at login and logout.
 *
 * <p>{@code invalidate()} existed for exactly this moment — "after a logout, the previous answer is
 * certainly wrong" — and was called from nowhere, so for up to the cache window after a logout the
 * agent would keep asserting READ-ONLY for a session that no longer existed.
 *
 * <p>That is the one stale answer this project cannot tolerate: every brief and alert states the
 * session mode, and READ-ONLY must never be asserted without having checked.
 */
class LogoutForgetsTheCachedModeTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-08-09T10:00:00Z"),
			ZoneOffset.UTC);

	/** Counts how often the real detection runs behind the cache. */
	private static final class CountingDetector extends SessionModeDetectorService {

		private int calls;

		@Override
		public Status detect(ScClient client) {
			this.calls++;
			return new Status(SessionMode.READ_ONLY, "read-only", null);
		}
	}

	/** Reports a clean logout without starting a process. */
	private static final class SucceedingTerminator extends SessionTerminatorService {

		SucceedingTerminator() {
			super("sc", Duration.ofSeconds(1), null);
		}

		@Override
		public Outcome logout() {
			return new Outcome("logged out", 0);
		}
	}

	@Test
	@DisplayName("after a logout the mode is detected afresh, not served from the cache")
	void logoutClearsTheCache() {
		CountingDetector real = new CountingDetector();
		CachedSessionModeService cached = new CachedSessionModeService(real, Duration.ofMinutes(5), CLOCK);
		// Never called — the cache answers every detect(). Offline so it cannot start a process.
		ScClient client = ScClient.offline(new CommandGuard(List.of("logout"), List.of()),
				Path.of("tests", "fixtures").toAbsolutePath().normalize());
		SessionTerminatorService terminator = new SucceedingTerminator();

		cached.detect(client);
		cached.detect(client);
		assertThat(real.calls).as("the cache is doing its job before the logout").isEqualTo(1);

		new SessionTools(client, cached, terminator).endBrokerSession(true);

		cached.detect(client);
		assertThat(real.calls).as("the answer after a logout must be freshly determined").isEqualTo(2);
	}
}
