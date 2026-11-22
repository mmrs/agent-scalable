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

	private static final Duration DAY = Duration.ofDays(1);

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

	/** Each user's settings codes in the last hour, held to {@code settings-codes-per-hour}. */
	private final Map<String, Deque<Instant>> confirmations = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Deque<Instant>> eldest) {
			return size() > LoginRateLimitService.this.login.trackedClients();
		}
	};

	/** Each user's wrong settings codes in the last hour, however many codes they were spread over. */
	private final Map<String, Deque<Instant>> misses = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Deque<Instant>> eldest) {
			return size() > LoginRateLimitService.this.login.trackedClients();
		}
	};

	/**
	 * The wrong settings codes a user may enter in an hour: what the sign-in cap allowed before
	 * settings had a cap of their own, so more codes an hour buys convenience, never more guesses.
	 */
	private int missBudget() {
		return this.login.attemptsPerCode() * this.login.codesPerHour();
	}

	/** Counts one wrong settings code; false once the hour's budget is spent. */
	public synchronized boolean trySettingsMiss(String user) {
		return tryRecord(this.misses.computeIfAbsent(user, ignored -> new ArrayDeque<>()), HOUR, missBudget());
	}

	/** Whether the user may still guess this hour, checked before a new settings code is sent. */
	public synchronized boolean settingsMissesLeft(String user) {
		Deque<Instant> recent = this.misses.get(user);
		if (Objects.isNull(recent)) {
			return true;
		}
		prune(recent, HOUR);
		return recent.size() < missBudget();
	}

	/**
	 * Counts one code for the configured address against its hourly limit, or refuses it. Only the
	 * owner is counted: other addresses get no code and leave no state, so no flood of them can
	 * reach this count, and the page answers every address alike whatever it returns.
	 */
	public synchronized boolean tryIssue() {
		prune(this.ownerDay, DAY);
		if (this.ownerDay.size() >= this.login.codesPerDay()) {
			return false;
		}
		if (!tryRecord(this.owner, HOUR, this.login.codesPerHour())) {
			return false;
		}
		this.ownerDay.addLast(this.clock.instant());
		return true;
	}

	/** The configured address's codes in the last day, for the daily cap. */
	private final Deque<Instant> ownerDay = new ArrayDeque<>();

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
				this.login.settingsCodesPerHour());
	}

	/** Counts one sign-in request from a client, or refuses it. */
	public synchronized boolean tryRequest(String client) {
		return tryRecord(this.requests.computeIfAbsent(client, key -> new ArrayDeque<>()),
				this.login.window(), this.login.requestsPerWindow());
	}

	private boolean tryRecord(Deque<Instant> times, Duration window, int limit) {
		prune(times, window);
		if (times.size() >= limit) {
			return false;
		}
		times.addLast(this.clock.instant());
		return true;
	}

	/** Drops what is older than the window, by the one boundary every count here uses. */
	private void prune(Deque<Instant> times, Duration window) {
		Instant since = this.clock.instant().minus(window);
		while (!times.isEmpty() && !times.peekFirst().isAfter(since)) {
			times.pollFirst();
		}
	}
}
