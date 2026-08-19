package capital.scalable.agent.broker.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;

/**
 * Remembers the session mode for a while instead of asking every time.
 *
 * <p>Mode detection costs a broker call and a snapshot needs one anyway, so without this every cycle
 * costs two. At a one-minute interval that is roughly fourteen hundred extra calls a day against a
 * rate-limited API, re-answering a question that changes only when the user logs in or out.
 *
 * <p>The previous system caches this for the same reason:
 * {@code header_cache_seconds = 300 — re-check the session mode at most this often}.
 *
 * <p>Failures are <b>not</b> cached. A determination of UNKNOWN or NOT LOGGED IN is exactly the
 * state a user is about to fix, and holding it for five minutes would leave the agent reporting a
 * stale problem after they had already logged back in.
 */
@RequiredArgsConstructor
public class CachedSessionModeService extends SessionModeDetectorService {

	private record Cached(Status status, Instant takenAt) {
	}

	private final SessionModeDetectorService delegate;

	private final Duration ttl;

	private final Clock clock;

	private final AtomicReference<Cached> cached = new AtomicReference<>();

	@Override
	public Status detect(ScClient client) {
		Instant now = this.clock.instant();
		Cached current = this.cached.get();

		// Taken-in-the-future means a clock step, not a fresh check: re-detect rather than let
		// the stale mode outlive the step.
		if (Objects.nonNull(current) && !now.isBefore(current.takenAt())
				&& current.takenAt().plus(this.ttl).isAfter(now)) {
			return current.status();
		}

		Status fresh = this.delegate.detect(client);
		if (isWorthCaching(fresh)) {
			this.cached.set(new Cached(fresh, now));
		}
		else {
			// Do not hold on to a problem the user is probably fixing right now.
			this.cached.set(null);
		}
		return fresh;
	}

	/** Only a settled answer is cached; a problem state is re-checked every time. */
	private static boolean isWorthCaching(Status status) {
		return status.session() == SessionMode.READ_ONLY
				|| status.session() == SessionMode.READ_WRITE;
	}

	/** Forget the cached mode — after a logout, the previous answer is certainly wrong. */
	@Override
	public void invalidate() {
		this.cached.set(null);
	}
}
