package capital.scalable.agent.broker.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads the one thing {@code sc}'s session file says about scope, and nothing else.
 *
 * <p>The CLI states the scope exactly once, in a line printed at sign-in. No later command
 * reports it — every response is an {@code {ok, command, data}} envelope with no scope field —
 * so the session file is the only place that answer survives.
 *
 * <p><strong>That file holds the access, refresh and id tokens.</strong> Only the {@code mode}
 * string and a one-way fingerprint of the session's id ever leave this class: nothing else is
 * returned, retained or logged, and no failure is reported with the file's contents attached.
 *
 * <p>A test pins this as the only production class that reads it. The cost of the probe is that
 * credentials pass through the JVM at all, which is worth paying once, here, and nowhere else.
 */
public class SessionFileModeService {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** The claim that names one sign-in: stable across the 20-minute token refreshes inside it. */
	private static final String SESSION_ID_CLAIM = "https://de.scalable.capital/session_id";

	/** Null switches the probe off, which is how a run with no CLI at all behaves. */
	private final Path sessionFile;

	public SessionFileModeService(Path sessionFile) {
		this.sessionFile = sessionFile;
	}

	/** No file to consult — every answer is "nothing declared". */
	public static SessionFileModeService disabled() {
		return new SessionFileModeService(null);
	}

	/**
	 * The mode the session declares, lower-cased, or empty when there is nothing to read.
	 *
	 * <p>Empty on every failure — absent file, unreadable file, malformed JSON, absent key. The
	 * caller reads empty as "no evidence" and falls through to UNKNOWN, so a probe that cannot
	 * answer never becomes a claim about scope.
	 */
	public String declaredMode() {
		if (Objects.isNull(this.sessionFile) || !Files.isReadable(this.sessionFile)) {
			return "";
		}
		try {
			JsonNode root = MAPPER.readTree(Files.readString(this.sessionFile));
			return modeOf(root);
		}
		catch (IOException | RuntimeException ex) {
			// Deliberately silent, exception included: anything said about this file risks saying
			// it with a token in hand. An unreadable session file is not an error worth that.
			return "";
		}
	}

	private static String modeOf(JsonNode root) {
		JsonNode mode = Objects.isNull(root) || !root.isObject() ? null : root.get("mode");
		return Objects.nonNull(mode) && mode.isString() ? mode.asString().toLowerCase(Locale.ROOT) : "";
	}

	private static final SignIn NONE = new SignIn("", "");

	/** @param mode what this very sign-in declares; empty means it declares none */
	public record SignIn(String fingerprint, String mode) {
	}

	/** The sign-in and its mode from one read, so a file rewritten between two never mixes them. */
	public SignIn signIn() {
		return read();
	}

	/**
	 * A fingerprint of the current sign-in, or empty when the file holds no session.
	 *
	 * <p>The hex SHA-256 of the access token's session-id claim. The claim is the same for every
	 * refreshed token of one sign-in and new at the next, so it tells a new sign-in from a refresh.
	 *
	 * <p>The hash cannot be turned back into the claim, and neither the token nor the claim leaves
	 * this method. Empty, silently, on every failure, as {@link #declaredMode()} is.
	 */
	public String sessionFingerprint() {
		return signIn().fingerprint();
	}

	private SignIn read() {
		if (Objects.isNull(this.sessionFile) || !Files.isReadable(this.sessionFile)) {
			return NONE;
		}
		try {
			JsonNode root = MAPPER.readTree(Files.readString(this.sessionFile));
			JsonNode token = Objects.isNull(root) ? null : root.at("/session/access_token");
			if (Objects.isNull(token) || !token.isString()) {
				return NONE;
			}
			String[] parts = token.asString().split("\\.");
			if (parts.length < 2) {
				return NONE;
			}
			JsonNode claims = MAPPER.readTree(Base64.getUrlDecoder().decode(parts[1]));
			JsonNode id = Objects.isNull(claims) ? null : claims.get(SESSION_ID_CLAIM);
			if (Objects.isNull(id) || !id.isString() || id.asString().isBlank()) {
				return NONE;
			}
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest(id.asString().getBytes(StandardCharsets.UTF_8));
			return new SignIn(HexFormat.of().formatHex(digest), modeOf(root));
		}
		catch (IOException | NoSuchAlgorithmException | RuntimeException ex) {
			// Silent for the reason declaredMode gives.
			return NONE;
		}
	}
}
