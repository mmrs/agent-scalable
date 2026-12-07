package capital.scalable.agent.console.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.security.web.authentication.rememberme.PersistentRememberMeToken;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;

import capital.scalable.agent.console.entity.SignInEntity;
import capital.scalable.agent.console.repository.SignInRepository;

/**
 * The console's remembered sign-ins, as Spring Security's remember-me stores them.
 *
 * <p>Tokens arrive here raw and are kept hashed; the remember-me service hashes what a cookie
 * presents before comparing. A sign-in past its absolute end is refused and removed, however
 * recently it was used.
 */
public class SignInService implements PersistentTokenRepository {

	private final SignInRepository signIns;

	private final Duration lifetime;

	private final Clock clock;

	/**
	 * When each sign-in this process has seen ends, so the check on every console request does not
	 * read the database. Ends made here are marked at once; one made by hand in the database is
	 * seen at the next recheck.
	 */
	private final Map<String, Checked> live = new ConcurrentHashMap<>();

	/** When a sign-in ends, and when the database last said so. */
	private record Checked(Instant ends, Instant at) {
	}

	private final Duration recheck;

	public SignInService(SignInRepository signIns, Duration lifetime, Duration recheck, Clock clock) {
		this.signIns = signIns;
		this.lifetime = lifetime;
		this.recheck = recheck;
		this.clock = clock;
	}

	@Override
	public void createNewToken(PersistentRememberMeToken token) {
		Instant now = this.clock.instant();
		this.signIns.save(new SignInEntity(token.getSeries(), token.getUsername(),
				hash(token.getTokenValue()), now, now, now.plus(this.lifetime), null, null));
	}

	@Override
	public void updateToken(String series, String tokenValue, Date lastUsed) {
		this.live.remove(series);
		this.signIns.findById(series).ifPresent(signIn -> this.signIns.save(
				signIn.used(hash(tokenValue), this.clock.instant())));
	}

	/** The stored token carries the hash, which is what the presented token is hashed to match. */
	@Override
	public PersistentRememberMeToken getTokenForSeries(String series) {
		Optional<SignInEntity> found = this.signIns.findById(series);
		if (found.isEmpty()) {
			return null;
		}
		SignInEntity signIn = found.get();
		if (!this.clock.instant().isBefore(signIn.expiresAt())) {
			this.signIns.deleteById(series);
			return null;
		}
		return new PersistentRememberMeToken(signIn.username(), signIn.series(), signIn.tokenHash(),
				Date.from(signIn.lastUsedAt()));
	}

	@Override
	public void removeUserTokens(String username) {
		markEnded(username);
		this.signIns.deleteByUsername(username);
	}

	/**
	 * Rotates the token if it is still {@code presentedHash}; false when another request rotated it
	 * first, which leaves that one's token in force.
	 */
	public boolean rotate(String series, String presentedHash, String nextToken) {
		return this.signIns.rotate(series, presentedHash, hash(nextToken), this.clock.instant()) > 0;
	}

	/**
	 * Gives a browser that never received the last renewal a token it will keep. It presented the
	 * token before the current one, so it still holds that; the current one is replaced, since no
	 * browser has it. False when another request recovered first, which leaves that one's cookie.
	 */
	public boolean recover(String series, String presentedHash, String currentHash, String nextToken) {
		return this.signIns.recover(series, presentedHash, currentHash, hash(nextToken),
				this.clock.instant()) > 0;
	}

	/** Whether a sign-in is still live; ended and expired ones are not. */
	public boolean isLive(String series) {
		Instant now = this.clock.instant();
		Checked known = this.live.get(series);
		if (Objects.nonNull(known) && (known.ends() == Instant.MIN
				|| now.isBefore(known.at().plus(this.recheck)))) {
			return now.isBefore(known.ends());
		}
		Instant ends;
		try {
			ends = this.signIns.findById(series).map(SignInEntity::expiresAt).orElse(Instant.MIN);
		}
		catch (RuntimeException ex) {
			// The database is out: a sign-in already known keeps its answer until it is back.
			if (Objects.nonNull(known)) {
				return now.isBefore(known.ends());
			}
			throw ex;
		}
		// Only if nothing marked it ended while the database was being read.
		Checked fresh = new Checked(ends, now);
		Checked kept = this.live.compute(series, (key, current) ->
				Objects.nonNull(current) && current.ends() == Instant.MIN ? current : fresh);
		return now.isBefore(kept.ends());
	}

	/**
	 * The user whose token from just before the last rotation this is, if that rotation was within
	 * {@code grace}: the request that crossed it carried the old token, and was not a thief.
	 */
	public Optional<String> justRotated(String series, String presentedHash, Duration grace) {
		return this.signIns.findById(series)
				.filter(signIn -> presentedHash.equals(signIn.previousTokenHash()))
				.filter(signIn -> this.clock.instant().isBefore(signIn.lastUsedAt().plus(grace))
						&& this.clock.instant().isBefore(signIn.expiresAt()))
				.map(SignInEntity::username);
	}

	/**
	 * How long ago a presented token was replaced, when it is the one replaced last; empty for an
	 * older one or an unknown sign-in. For the log only: it tells a crossed request from a lost cookie.
	 */
	public Optional<Duration> replacedAgo(String series, String presentedHash) {
		return this.signIns.findById(series)
				.filter(signIn -> presentedHash.equals(signIn.previousTokenHash()))
				.map(signIn -> Duration.between(signIn.lastUsedAt(), this.clock.instant()));
	}

	public List<SignInEntity> list(String username) {
		return this.signIns.findByUsernameOrderByStartedAtDesc(username).stream()
				.filter(signIn -> this.clock.instant().isBefore(signIn.expiresAt()))
				.toList();
	}

	/** Ends one sign-in, only if it belongs to this user. */
	public void end(String username, String series) {
		this.signIns.findById(series)
				.filter(signIn -> signIn.username().equals(username))
				.ifPresent(signIn -> {
					this.live.put(series, new Checked(Instant.MIN, this.clock.instant()));
					this.signIns.deleteById(series);
				});
	}

	/** What a sign-in is, as its browser named itself; empty once it is gone. */
	public Optional<String> device(String series) {
		return this.signIns.findById(series)
				.map(signIn -> Objects.requireNonNullElse(signIn.device(), "Unknown device"));
	}

	/** Records what signed in, for the profile page to name it. */
	public void name(String series, String device) {
		this.signIns.findById(series).ifPresent(signIn -> this.signIns.save(signIn.named(device)));
	}

	/**
	 * A short name for what a browser says it is: its system and its browser. Only for telling one
	 * sign-in from another on the profile page; a browser can claim to be anything.
	 */
	public static String deviceOf(String userAgent) {
		String agent = Objects.toString(userAgent, "");
		String system = agent.contains("iPhone") ? "iPhone"
				: agent.contains("iPad") ? "iPad"
				: agent.contains("Android") ? "Android"
				: agent.contains("Windows") ? "Windows"
				: agent.contains("CrOS") ? "ChromeOS"
				: agent.contains("Macintosh") ? "Mac"
				: agent.contains("Linux") ? "Linux"
				: null;
		String browser = agent.contains("Telegram") ? "Telegram"
				: agent.contains("Edg") ? "Edge"
				: agent.contains("SamsungBrowser") ? "Samsung Internet"
				: agent.contains("OPR/") ? "Opera"
				: agent.contains("Firefox/") || agent.contains("FxiOS") ? "Firefox"
				: agent.contains("CriOS") || agent.contains("Chrome/") ? "Chrome"
				: agent.contains("Safari/") ? "Safari"
				: null;
		if (Objects.isNull(system) && Objects.isNull(browser)) {
			return "Unknown device";
		}
		return Objects.isNull(system) ? browser
				: Objects.isNull(browser) ? system : system + " · " + browser;
	}

	/**
	 * Marks each of the user's sign-ins ended in the cache before the rows go. A mark, not a removed
	 * entry: a check running meanwhile could otherwise cache the expiry of a row about to vanish.
	 */
	private void markEnded(String username) {
		this.signIns.findByUsernameOrderByStartedAtDesc(username)
				.forEach(signIn -> this.live.put(signIn.series(),
						new Checked(Instant.MIN, this.clock.instant())));
	}

	public void endAll(String username) {
		markEnded(username);
		this.signIns.deleteByUsername(username);
	}

	public static String hash(String token) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(token.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is required by every JVM", ex);
		}
	}
}
