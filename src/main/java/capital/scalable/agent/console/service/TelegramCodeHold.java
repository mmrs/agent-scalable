package capital.scalable.agent.console.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;

import capital.scalable.agent.config.ConsoleProperties;

/**
 * One console action held until the code sent to Telegram comes back, as a settings change is.
 *
 * <p>In memory: an action that waits for it either ends the process or is over within minutes,
 * and a restart forgets it harmlessly. Expiry, attempts and the hourly budget are the settings
 * code's, shared with it, so two pages cannot double the guesses.
 */
public class TelegramCodeHold {

	/** Refused before a code is sent, or once it cannot be used; said as the page shows it. */
	public static class RefusedException extends RuntimeException {

		public RefusedException(String message) {
			super(message);
		}
	}

	private record Held(String user, String salt, String hash, Instant expiresAt, int attempts) {
	}

	private final LoginCodeDeliveryService delivery;

	private final ConsoleProperties.Login limits;

	private final LoginRateLimitService limiter;

	private final Clock clock;

	/** What the refusals end with: "Nothing was restarted." */
	private final String nothing;

	private Held held;

	public TelegramCodeHold(LoginCodeDeliveryService delivery, ConsoleProperties.Login limits,
			LoginRateLimitService limiter, Clock clock, String nothing) {
		this.delivery = delivery;
		this.limits = limits;
		this.limiter = limiter;
		this.clock = clock;
		this.nothing = nothing;
	}

	/** Sends a code in the text {@code message(code, ttl)} builds; returns when it expires. */
	public synchronized Instant issue(String user, BiFunction<String, Duration, String> message) {
		if (!this.limiter.settingsMissesLeft(user)) {
			throw new RefusedException("Too many wrong codes in the last hour. Wait a while and try "
					+ "again. " + this.nothing);
		}
		if (!this.limiter.tryConfirmation(user)) {
			throw new RefusedException("Too many codes were asked for in the last hour. Wait a while "
					+ "and try again. " + this.nothing);
		}
		String code = LoginCodeService.newCode();
		String salt = HexFormat.of().formatHex(LoginCodeService.bytes(16));
		Instant expiresAt = this.clock.instant().plus(this.limits.codeTtl());
		this.held = new Held(user, salt, LoginCodeService.hash(salt, code), expiresAt, 0);
		if (!this.delivery.sendTelegram(message.apply(code, this.limits.codeTtl()))) {
			this.held = null;
			throw new RefusedException("The code could not be sent to Telegram. " + this.nothing);
		}
		return expiresAt;
	}

	/** When this user's code expires, while it can still be used. */
	public synchronized Optional<Instant> pending(String user) {
		return Optional.ofNullable(this.held)
				.filter(held -> held.user().equals(user) && this.clock.instant().isBefore(held.expiresAt()))
				.map(Held::expiresAt);
	}

	public synchronized void cancel(String user) {
		if (Objects.nonNull(this.held) && this.held.user().equals(user)) {
			this.held = null;
		}
	}

	/**
	 * True once, for the right code in time, which is then gone. A miss counts against the code
	 * and the hour's budget, and the last allowed one ends it; a spent budget ends it unread.
	 */
	public synchronized boolean claim(String user, String code) {
		if (pending(user).isEmpty()) {
			cancel(user);
			return false;
		}
		Held request = this.held;
		if (!this.limiter.settingsMissesLeft(user)) {
			this.held = null;
			throw new RefusedException("Too many wrong codes in the last hour, so this code no longer "
					+ "works. Wait a while and try again. " + this.nothing);
		}
		String offered = Objects.toString(code, "").strip();
		boolean matches = MessageDigest.isEqual(
				LoginCodeService.hash(request.salt(), offered).getBytes(StandardCharsets.US_ASCII),
				request.hash().getBytes(StandardCharsets.US_ASCII));
		if (!matches) {
			int attempts = request.attempts() + 1;
			this.held = !this.limiter.trySettingsMiss(user) || attempts >= this.limits.attemptsPerCode()
					? null
					: new Held(request.user(), request.salt(), request.hash(), request.expiresAt(), attempts);
			return false;
		}
		this.held = null;
		return true;
	}
}
