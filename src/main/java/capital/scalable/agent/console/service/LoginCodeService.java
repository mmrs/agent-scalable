package capital.scalable.agent.console.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import org.springframework.security.authentication.ott.DefaultOneTimeToken;
import org.springframework.security.authentication.ott.GenerateOneTimeTokenRequest;
import org.springframework.security.authentication.ott.OneTimeToken;
import org.springframework.security.authentication.ott.OneTimeTokenAuthenticationToken;
import org.springframework.security.authentication.ott.OneTimeTokenService;

import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.console.entity.LoginCodeEntity;
import capital.scalable.agent.console.repository.LoginCodeRepository;

/**
 * Six-digit sign-in codes for the one configured address.
 *
 * <p>Issuing for any other address returns a code that is never stored or sent, so the caller
 * takes the same path either way. A code is stored only as a salted hash, works once, and dies
 * after the configured number of wrong tries.
 */
public class LoginCodeService implements OneTimeTokenService {

	/** What issuing decided, read by the handler that delivers. */
	public enum Outcome {
		ISSUED,
		/** Not the configured address: nothing stored, nothing to send. */
		NOT_ALLOWED,
		/** The hourly limit is spent: nothing stored, nothing to send. */
		LIMITED
	}

	/** A code with what issuing decided about it. */
	public record IssuedCode(String tokenValue, String username, Instant expiresAt, Outcome outcome)
			implements OneTimeToken {

		@Override
		public String getTokenValue() {
			return this.tokenValue;
		}

		@Override
		public String getUsername() {
			return this.username;
		}

		@Override
		public Instant getExpiresAt() {
			return this.expiresAt;
		}
	}

	private static final SecureRandom RANDOM = new SecureRandom();

	private final ConsoleProperties.Login login;

	private final LoginCodeRepository codes;

	private final LoginRateLimitService limits;

	private final Clock clock;

	/**
	 * How a new code is stored: at once by default, off the request thread in the application, so
	 * the configured address does not answer slower than any other for the database write.
	 */
	private Consumer<Runnable> writer = Runnable::run;

	/** An address longer than any email address can be is refused before anything is kept for it. */
	private static final int LONGEST_ADDRESS = 254;

	public LoginCodeService(ConsoleProperties.Login login, LoginCodeRepository codes,
			LoginRateLimitService limits, Clock clock) {
		this.login = login;
		this.codes = codes;
		this.limits = limits;
		this.clock = clock;
	}

	public void writeWith(Consumer<Runnable> writer) {
		this.writer = writer;
	}

	/** The configured address, normalised; empty when sign-in is off. */
	public Optional<String> allowed() {
		return this.login.enabled()
				? Optional.of(normalise(this.login.email())) : Optional.empty();
	}

	@Override
	public IssuedCode generate(GenerateOneTimeTokenRequest request) {
		Instant expiresAt = this.clock.instant().plus(this.login.codeTtl());
		String requested = normalise(request.getUsername());
		String code = newCode();
		if (requested.length() > LONGEST_ADDRESS) {
			return new IssuedCode(code, "", expiresAt, Outcome.NOT_ALLOWED);
		}
		// Only the configured address is counted, and the page answers every outcome alike: neither
		// a spent hour nor its absence can tell a stranger which address is the real one.
		if (!allowed().map(requested::equals).orElse(false)) {
			return new IssuedCode(code, requested, expiresAt, Outcome.NOT_ALLOWED);
		}
		if (!this.limits.tryIssue()) {
			return new IssuedCode(code, requested, expiresAt, Outcome.LIMITED);
		}
		// Salted, hashed and stored off the request thread, so the owner's answer does no more work
		// before it leaves than a stranger's.
		this.writer.accept(() -> {
			String salt = HexFormat.of().formatHex(bytes(16));
			persist(new LoginCodeEntity(requested, salt, hash(salt, code), expiresAt, 0));
		});
		return new IssuedCode(code, requested, expiresAt, Outcome.ISSUED);
	}

	/**
	 * Under the same lock as {@link #consume}, so a wrong guess being counted cannot write the old
	 * code back over a new one stored meanwhile.
	 */
	private synchronized void persist(LoginCodeEntity code) {
		this.codes.save(code);
	}

	/** Whether this code is the one stored for the address, so a code that failed to store is not sent. */
	public synchronized boolean holds(String address, String code) {
		return this.codes.findById(address)
				.map(stored -> MessageDigest.isEqual(
						hash(stored.salt(), code).getBytes(StandardCharsets.US_ASCII),
						stored.hash().getBytes(StandardCharsets.US_ASCII)))
				.orElse(false);
	}

	/** Null for anything but the live code, entered in time; a miss counts against it. */
	@Override
	public synchronized OneTimeToken consume(OneTimeTokenAuthenticationToken token) {
		Optional<String> username = allowed();
		if (username.isEmpty()) {
			return null;
		}
		Optional<LoginCodeEntity> live = this.codes.findById(username.get());
		if (live.isEmpty()) {
			return null;
		}
		LoginCodeEntity code = live.get();
		Instant now = this.clock.instant();
		if (!now.isBefore(code.expiresAt())) {
			this.codes.deleteById(code.username());
			return null;
		}
		String offered = Objects.toString(token.getTokenValue(), "").strip();
		boolean matches = MessageDigest.isEqual(
				hash(code.salt(), offered).getBytes(StandardCharsets.US_ASCII),
				code.hash().getBytes(StandardCharsets.US_ASCII));
		if (matches) {
			this.codes.deleteById(code.username());
			return new DefaultOneTimeToken(offered, code.username(), code.expiresAt());
		}
		LoginCodeEntity tried = code.withAttempt();
		if (tried.attempts() >= this.login.attemptsPerCode()) {
			this.codes.deleteById(code.username());
		}
		else {
			this.codes.save(tried);
		}
		return null;
	}

	static String normalise(String address) {
		return Objects.toString(address, "").strip().toLowerCase(Locale.ROOT);
	}

	static String newCode() {
		return String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
	}

	static byte[] bytes(int length) {
		byte[] bytes = new byte[length];
		RANDOM.nextBytes(bytes);
		return bytes;
	}

	static String hash(String salt, String code) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(
					digest.digest((salt + ":" + code).getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is required by every JVM", ex);
		}
	}
}
