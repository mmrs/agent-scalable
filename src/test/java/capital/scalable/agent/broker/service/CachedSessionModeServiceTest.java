package capital.scalable.agent.broker.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Detection costs a broker call. At a one-minute cycle, re-answering a question that changes only
 * on login or logout would spend roughly fourteen hundred calls a day doing it.
 */
class CachedSessionModeServiceTest {

	/** A clock the test moves by hand. */
	private static final class MovableClock extends Clock {

		private final AtomicReference<Instant> now =
				new AtomicReference<>(Instant.parse("2026-08-09T10:00:00Z"));

		@Override
		public Instant instant() {
			return this.now.get();
		}

		@Override
		public ZoneOffset getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		void advance(Duration amount) {
			this.now.updateAndGet(instant -> instant.plus(amount));
		}
	}

	/** Counts detections and returns whatever the test set. */
	private static final class CountingDetector extends SessionModeDetectorService {

		private final AtomicInteger calls = new AtomicInteger();

		private final AtomicReference<SessionMode> mode = new AtomicReference<>(SessionMode.READ_ONLY);

		@Override
		public Status detect(ScClient client) {
			this.calls.incrementAndGet();
			return new Status(this.mode.get(), "someone", "test");
		}
	}

	@Test
	@DisplayName("a settled mode is detected once and reused")
	void settledModeIsCached() {
		CountingDetector detector = new CountingDetector();
		CachedSessionModeService cached = new CachedSessionModeService(detector, Duration.ofMinutes(5),
				new MovableClock());

		for (int i = 0; i < 10; i++) {
			assertThat(cached.detect(null).session()).isEqualTo(SessionMode.READ_ONLY);
		}
		assertThat(detector.calls).hasValue(1);
	}

	@Test
	@DisplayName("the cache expires, so a logout is noticed")
	void cacheExpires() {
		CountingDetector detector = new CountingDetector();
		MovableClock clock = new MovableClock();
		CachedSessionModeService cached = new CachedSessionModeService(detector, Duration.ofMinutes(5), clock);

		cached.detect(null);
		clock.advance(Duration.ofMinutes(6));
		cached.detect(null);

		assertThat(detector.calls).hasValue(2);
	}

	@Test
	@DisplayName("a problem state is never cached — the user is probably fixing it")
	void problemStatesAreNotCached() {
		// Holding NOT LOGGED IN for five minutes would report a stale problem after the user had
		// already logged back in.
		CountingDetector detector = new CountingDetector();
		detector.mode.set(SessionMode.NOT_LOGGED_IN);
		CachedSessionModeService cached = new CachedSessionModeService(detector, Duration.ofMinutes(5),
				new MovableClock());

		cached.detect(null);
		cached.detect(null);
		cached.detect(null);

		assertThat(detector.calls).hasValue(3);
	}

	@Test
	@DisplayName("an UNKNOWN mode is re-checked every time")
	void unknownIsNotCached() {
		CountingDetector detector = new CountingDetector();
		detector.mode.set(SessionMode.UNKNOWN);
		CachedSessionModeService cached = new CachedSessionModeService(detector, Duration.ofMinutes(5),
				new MovableClock());

		cached.detect(null);
		cached.detect(null);

		assertThat(detector.calls).hasValue(2);
	}

	@Test
	@DisplayName("recovery is seen immediately, without waiting out the cache")
	void recoveryIsImmediate() {
		CountingDetector detector = new CountingDetector();
		detector.mode.set(SessionMode.NOT_LOGGED_IN);
		CachedSessionModeService cached = new CachedSessionModeService(detector, Duration.ofMinutes(5),
				new MovableClock());

		assertThat(cached.detect(null).session()).isEqualTo(SessionMode.NOT_LOGGED_IN);
		detector.mode.set(SessionMode.READ_ONLY);

		assertThat(cached.detect(null).session()).isEqualTo(SessionMode.READ_ONLY);
	}

	@Test
	@DisplayName("invalidating forgets a settled mode, for use after a logout")
	void invalidateClears() {
		CountingDetector detector = new CountingDetector();
		CachedSessionModeService cached = new CachedSessionModeService(detector, Duration.ofMinutes(5),
				new MovableClock());

		cached.detect(null);
		cached.invalidate();
		cached.detect(null);

		assertThat(detector.calls).hasValue(2);
	}
}
