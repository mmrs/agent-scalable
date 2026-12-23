package capital.scalable.agent.console.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.config.SettingsCatalogue;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.config.service.SettingsService.RefusedChangeException;
import capital.scalable.agent.console.entity.SettingChangeEntity;
import capital.scalable.agent.console.repository.SettingChangeRepository;

/**
 * A settings change from the console, held until the code sent to Telegram comes back.
 *
 * <p>A sign-in rests on the email account alone; this second factor means that account is enough
 * to read the settings but not to change them. The value is checked before any code is sent, and
 * again when it is written. Expiry and the attempt limit are the sign-in code's.
 */
public class SettingChangeService {

	/** A confirmed change, with what the save left behind: in force or not, pending, still refused. */
	public record Applied(String key, Object value, boolean live, SettingsService.Saved saved) {
	}

	/** A failure at or after the claim: the code may be gone, the value may or may not be stored. */
	public static class CodeSpentException extends RuntimeException {

		CodeSpentException(RuntimeException cause) {
			super(cause.getClass().getSimpleName(), cause);
		}
	}

	/** What waits for a code, as the page shows it. */
	public record Pending(String key, Object value, Instant expiresAt) {
	}

	private final SettingsService settings;

	private final SettingChangeRepository changes;

	private final LoginCodeDeliveryService delivery;

	private final ConsoleProperties.Login limits;

	private final Clock clock;

	private final LoginRateLimitService limiter;

	/** Each user's last applied change and when, so a second post of the same code reads as done. */
	private final Map<String, Map.Entry<Applied, Instant>> applied = new ConcurrentHashMap<>();

	public SettingChangeService(SettingsService settings, SettingChangeRepository changes,
			LoginCodeDeliveryService delivery, ConsoleProperties.Login limits,
			LoginRateLimitService limiter, Clock clock) {
		this.limiter = limiter;
		this.settings = settings;
		this.changes = changes;
		this.delivery = delivery;
		this.limits = limits;
		this.clock = clock;
	}

	/** Checks the form's value and sends a code; nothing is sent for a value that would be refused. */
	public Pending propose(String user, String key, String text) {
		String name = Objects.toString(key, "").strip();
		return hold(user, name, this.settings.prepare(name, text));
	}

	/** The seed's default, through the same check and the same code. */
	public Pending reset(String user, String key) {
		String name = Objects.toString(key, "").strip();
		Object fallback = this.settings.defaultOf(name);
		if (Objects.isNull(fallback)) {
			throw new RefusedChangeException(
					"'%s' has no shipped default. Nothing was changed.".formatted(name));
		}
		this.settings.check(name, fallback);
		return hold(user, name, fallback);
	}

	private Pending hold(String user, String key, Object value) {
		admit(user);
		String code = LoginCodeService.newCode();
		String salt = HexFormat.of().formatHex(LoginCodeService.bytes(16));
		Instant expiresAt = this.clock.instant().plus(this.limits.codeTtl());
		store(new SettingChangeEntity(user, key, value, salt, LoginCodeService.hash(salt, code),
				expiresAt, 0));
		if (!this.delivery.sendTelegram(telegramText(key, SettingsService.display(value), code,
				this.limits.codeTtl()))) {
			discard(user, LoginCodeService.hash(salt, code));
			throw new RefusedChangeException(
					"The code could not be sent to Telegram. Nothing was changed.");
		}
		return new Pending(key, value, expiresAt);
	}

	/**
	 * At most {@code settings-codes-per-hour} codes an hour, and none once the hour's wrong guesses
	 * are spent: that budget, not the code count, is what keeps a session from guessing past it.
	 */
	private void admit(String user) {
		if (!this.limiter.settingsMissesLeft(user)) {
			throw new RefusedChangeException("Too many wrong codes in the last hour. Wait a while and "
					+ "save again. Nothing was changed.");
		}
		if (!this.limiter.tryConfirmation(user)) {
			throw new RefusedChangeException("Too many codes were asked for in the last hour. "
					+ "Wait a while and save again. Nothing was changed.");
		}
	}

	/** Under the lock {@link #confirm} holds, so a miss being counted cannot restore a replaced change. */
	private synchronized void store(SettingChangeEntity change) {
		this.applied.remove(change.username());   // an earlier change's answer must not stand in for this one's
		this.changes.save(change);
	}

	/** The change waiting for this user's code, while it can still be confirmed. */
	public Optional<Pending> pending(String user) {
		return this.changes.findById(user)
				.filter(change -> this.clock.instant().isBefore(change.expiresAt()))
				.map(change -> new Pending(change.key(), change.value(), change.expiresAt()));
	}

	public synchronized void cancel(String user) {
		this.applied.remove(user);
		this.changes.deleteById(user);
	}

	/**
	 * Drops this user's change only if it still carries this code, under the lock {@link #confirm}
	 * holds, so a miss being counted cannot restore it afterwards.
	 */
	private synchronized void discard(String user, String hash) {
		this.changes.deleteByUsernameAndHash(user, hash);
	}

	/**
	 * Writes the held change if the code matches in time; empty for a wrong or late code. A miss
	 * counts against it, and the last allowed miss discards it.
	 *
	 * <p>Throws {@link RefusedChangeException} once the hour's wrong guesses are spent (the code gone
	 * unread), or when the value is refused after the code was used; {@link CodeSpentException} when
	 * claiming or writing fails.
	 */
	public synchronized Optional<Applied> confirm(String user, String code) {
		Optional<SettingChangeEntity> held = this.changes.findById(user);
		if (held.isEmpty()) {
			return Optional.empty();
		}
		SettingChangeEntity change = held.get();
		if (!this.clock.instant().isBefore(change.expiresAt())) {
			this.changes.deleteById(user);
			return Optional.empty();
		}
		// Spent guesses end the code before it is compared, so the budget is a bound, not one short.
		if (!this.limiter.settingsMissesLeft(user)) {
			this.changes.deleteById(user);
			throw new RefusedChangeException("Too many wrong codes in the last hour, so this code no "
					+ "longer works. Wait a while and save again. Nothing was changed.");
		}
		String offered = Objects.toString(code, "").strip();
		boolean matches = MessageDigest.isEqual(
				LoginCodeService.hash(change.salt(), offered).getBytes(StandardCharsets.US_ASCII),
				change.hash().getBytes(StandardCharsets.US_ASCII));
		if (!matches) {
			SettingChangeEntity tried = change.withAttempt();
			// Past the hour's guesses the code dies too, however many tries it had left.
			if (!this.limiter.trySettingsMiss(user) || tried.attempts() >= this.limits.attemptsPerCode()) {
				this.changes.deleteById(user);
			}
			else {
				this.changes.save(tried);
			}
			return Optional.empty();
		}
		// Claimed in the database before it is applied: only the call that removed it applies it, so
		// no failure, retry or restart can apply one code twice or write it back over a newer value.
		try {
			if (this.changes.deleteByUsernameAndHash(user, change.hash()) == 0) {
				return Optional.empty();
			}
		}
		catch (RuntimeException ex) {
			throw new CodeSpentException(ex);   // the delete may have landed before the failure
		}
		SettingsService.Saved saved;
		try {
			saved = this.settings.save(change.key(), change.value(), "console");
		}
		catch (RefusedChangeException ex) {
			throw new RefusedChangeException(ex.getMessage() + " The code is used up.");
		}
		catch (RuntimeException ex) {
			throw new CodeSpentException(ex);
		}
		Applied done = new Applied(change.key(), change.value(), SettingsCatalogue.isLive(change.key()), saved);
		this.applied.put(user, Map.entry(done, this.clock.instant()));
		return Optional.of(done);
	}

	/**
	 * The change this user's code applied, while that code would still have been in time: a
	 * second post of it (a double tap during a slow save) finds nothing held, and is answered
	 * with what the first did rather than with "did not work".
	 */
	public Optional<Applied> justApplied(String user) {
		return Optional.ofNullable(this.applied.get(user))
				.filter(entry -> this.clock.instant().isBefore(entry.getValue().plus(this.limits.codeTtl())))
				.map(Map.Entry::getKey);
	}

	/** The confirmation as Telegram shows it: what will change, so a code is never confirmed blind. */
	public static String telegramText(String key, String value, String code, Duration ttl) {
		return "⚙️ Console settings change: " + key + " → " + value + "\nCode: " + code
				+ "\nWorks once, for " + ttl.toMinutes() + " minutes. If you did not ask for it, "
				+ "ignore it and nothing changes.";
	}
}
