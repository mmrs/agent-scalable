package capital.scalable.agent.console.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import capital.scalable.agent.config.ConsoleProperties;

/**
 * The console's sign-in limits, and the settings code cap, held in memory.
 *
 * <p>A restart resets them, which costs nothing: it takes a minute, and codes expire in five.
 *
 * <p>The per-client and settings maps are bounded by {@code tracked-clients}, dropping their oldest
 * entry; the code cap counts the configured address alone.
 */
public class LoginRateLimitService {

	private static final Duration HOUR = Duration.ofHours(1);

	private final ConsoleProperties.Login login;

	private final Clock clock;

	/** The configured address's codes in the last hour; no other address is counted at all. */
	private final Deque<Instant> owner = new ArrayDeque<>();

	private final Map<String, Deque<Instant>> requests = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Deque<Instant>> eldest) {
			return size() > LoginRateLimitService.this.login.trackedClients();
		}
	};

	public LoginRateLimitService(ConsoleProperties.Login login, Clock clock) {
		this.login = login;
		this.clock = clock;
	}

	/** Each user's settings codes in the last hour, held to the same cap as sign-in codes. */
	private final Map<String, Deque<Instant>> confirmations = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Deque<Instant>> eldest) {
			return size() > LoginRateLimitService.this.login.trackedClients();
		}
	};

	/**
	 * Counts one code for the configured address against its hourly limit, or refuses it. Only the
	 * owner is counted: other addresses get no code and leave no state, so no flood of them can
	 * reach this count, and the page answers every address alike whatever it returns.
	 */
	public synchronized boolean tryIssue() {
		return tryRecord(this.owner, HOUR, this.login.codesPerHour());
	}

	/** When the owner was last told the codes are spent; the notice comes once per code hour. */
	private Instant spentTold;

	/** Whether a notice is claimed and not yet reported back, so a burst of refusals makes one attempt. */
	private boolean spentSending;

	/**
	 * Claims the spent notice: true at most once per hour the codes are counted in, and never while
	 * an attempt is in flight. The claimer reports back through {@link #spentSent}.
	 */
	public synchronized boolean claimSpentNotice() {
		Instant now = this.clock.instant();
		if (this.spentSending
				|| (Objects.nonNull(this.spentTold) && now.isBefore(this.spentTold.plus(HOUR)))) {
			return false;
		}
		this.spentSending = true;
		return true;
	}

	/** When the spent hour was last written to the Activity history. */
	private Instant spentRecorded;

	/**
	 * Whether to write the spent hour to the Activity history: once per hour, delivered or not, so
	 * refused requests from the internet cannot grow a history that has no TTL.
	 */
	public synchronized boolean recordSpent() {
		Instant now = this.clock.instant();
		if (Objects.nonNull(this.spentRecorded) && now.isBefore(this.spentRecorded.plus(HOUR))) {
			return false;
		}
		this.spentRecorded = now;
		return true;
	}

	/** Ends a claimed attempt; only a delivered notice starts the hour, a failed one is claimable again. */
	public synchronized void spentSent(boolean delivered) {
		this.spentSending = false;
		if (delivered) {
			this.spentTold = this.clock.instant();
		}
	}

	/** Counts one settings code for a user against the hourly cap, or refuses it. */
	public synchronized boolean tryConfirmation(String user) {
		return tryRecord(this.confirmations.computeIfAbsent(user, ignored -> new ArrayDeque<>()), HOUR,
				this.login.codesPerHour());
	}

	/** Counts one sign-in request from a client, or refuses it. */
	public synchronized boolean tryRequest(String client) {
		return tryRecord(this.requests.computeIfAbsent(client, key -> new ArrayDeque<>()),
				this.login.window(), this.login.requestsPerWindow());
	}

	private boolean tryRecord(Deque<Instant> times, Duration window, int limit) {
		Instant now = this.clock.instant();
		Instant since = now.minus(window);
		while (!times.isEmpty() && !times.peekFirst().isAfter(since)) {
			times.pollFirst();
		}
		if (times.size() >= limit) {
			return false;
		}
		times.addLast(now);
		return true;
	}
}
