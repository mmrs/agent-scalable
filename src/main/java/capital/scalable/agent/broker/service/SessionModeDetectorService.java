package capital.scalable.agent.broker.service;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.broker.model.SessionMode;

/**
 * Works out what the broker session actually permits.
 *
 * <p>Never assumes. If the CLI answers but says nothing about scope, the answer is
 * {@link SessionMode#UNKNOWN} — reporting READ-ONLY there would claim a guarantee nobody checked,
 * and that badge appears on every artifact the agent produces.
 *
 * <p>The distinction between "the CLI has nothing to say about scope" and "the call failed"
 * matters to the user, because only one of them is worth investigating. An amber badge that can
 * never clear trains the eye to skip amber badges.
 */
public class SessionModeDetectorService {

	/**
	 * Discard any remembered answer.
	 *
	 * <p>Nothing to forget here — this detector asks every time. It exists so a caller that has
	 * just changed the session can say so without knowing whether the detector it holds caches,
	 * and {@link CachedSessionModeService} overrides it.
	 */
	public void invalidate() {
	}

	/** Where a read-only flag has been observed, across CLI versions. */
	private static final List<String> READ_ONLY_PATHS = List.of(
			"readOnly", "read_only", "localReadOnly", "local_read_only",
			"session.readOnly", "session.read_only", "session.localReadOnly",
			"auth.readOnly", "permissions.readOnly", "restrictions.readOnly");

	private static final List<String> MODE_PATHS = List.of(
			"mode", "session.mode", "sessionMode", "accessMode", "scope", "session.scope");

	private static final List<String> SCOPE_PATHS = List.of(
			"scopes", "session.scopes", "permissions", "grantedScopes");

	private static final List<String> WRITE_SCOPE_HINTS =
			List.of("trade", "write", "order", "execute");

	/** The CLI answered; it simply does not report scope. Distinct from a failed call. */
	public static final String NO_SCOPE_REPORTED =
			"`sc` does not report session scope — read-only cannot be proven here. "
					+ "Orders are blocked by the allow-list regardless.";

	/**
	 * @param detail why the mode is what it is, for the badge's tooltip and the logs
	 */
	public record Status(SessionMode session, String subject, String detail) {
	}

	public Status detect(ScClient client) {
		try {
			return fromWhoami(client.run("whoami"));
		}
		catch (BrokerException.SessionExpired ex) {
			return new Status(SessionMode.NOT_LOGGED_IN, null, ex.getMessage());
		}
		catch (BrokerException.NotAllowListed ex) {
			return new Status(SessionMode.NOT_ALLOWLISTED, null, ex.getMessage());
		}
		catch (BrokerException.NotInstalled ex) {
			// Its own badge, not UNKNOWN: "could not determine" invites a retry, while a missing
			// binary needs an install and will fail identically until someone does one.
			return new Status(SessionMode.NOT_INSTALLED, null, ex.getMessage());
		}
		catch (BrokerException ex) {
			// A failure to determine is not a determination of safety.
			return new Status(SessionMode.UNKNOWN, null, "could not determine: " + ex.getMessage());
		}
	}

	Status fromWhoami(JsonNode payload) {
		String subject = text(payload, "subject", "user", "userId", "sub", "email", "name");

		Boolean readOnly = bool(payload, READ_ONLY_PATHS);
		if (Objects.nonNull(readOnly)) {
			return new Status(readOnly ? SessionMode.READ_ONLY : SessionMode.READ_WRITE,
					subject, "reported by the CLI");
		}

		String mode = lower(text(payload, MODE_PATHS.toArray(String[]::new)));
		if (!mode.isBlank()) {
			// Write evidence first, and it vetoes a read-only claim. The other order reported READ-ONLY for
			// mode="read-only+trade" — a string naming a write verb — which is asserting read-only without
			// having checked. The scopes branch below already reads it this way; this one did not.
			if (WRITE_SCOPE_HINTS.stream().anyMatch(mode::contains)) {
				return new Status(SessionMode.READ_WRITE, subject, "reported as " + mode);
			}
			// Matched the way the reference implementation does: "read" plus an only-ish token,
			// rather than three fixed spellings. "read only" with a space is a real CLI rendering
			// and previously fell through to UNKNOWN here while reading READ-ONLY in Python.
			if (mode.contains("read") && (mode.contains("only") || mode.endsWith("ro"))) {
				return new Status(SessionMode.READ_ONLY, subject, "reported as " + mode);
			}
		}

		JsonNode scopes = at(payload, SCOPE_PATHS);
		if (Objects.nonNull(scopes) && scopes.isArray() && !scopes.isEmpty()) {
			boolean writable = false;
			for (JsonNode scope : scopes) {
				String value = lower(scope.asText());
				writable |= WRITE_SCOPE_HINTS.stream().anyMatch(value::contains);
			}
			return new Status(writable ? SessionMode.READ_WRITE : SessionMode.READ_ONLY,
					subject, "derived from granted scopes");
		}

		return new Status(SessionMode.UNKNOWN, subject, NO_SCOPE_REPORTED);
	}

	private static JsonNode at(JsonNode root, List<String> paths) {
		for (String path : paths) {
			JsonNode node = root;
			for (String segment : path.split("\\.")) {
				if (Objects.isNull(node)) {
					break;
				}
				node = node.get(segment);
			}
			if (Objects.nonNull(node) && !node.isNull()) {
				return node;
			}
		}
		return null;
	}

	/**
	 * The read-only flag, whether the CLI renders it as a JSON boolean or as the string "true".
	 *
	 * <p>Only those two spellings count. Anything else returns null so the caller falls through to
	 * the remaining evidence and ultimately to UNKNOWN, which is the safe answer — a flag that
	 * cannot be read is not a flag that says read-only.
	 */
	private static Boolean bool(JsonNode root, List<String> paths) {
		JsonNode node = at(root, paths);
		if (Objects.isNull(node)) {
			return null;
		}
		if (node.isBoolean()) {
			return node.asBoolean();
		}
		if (node.isString()) {
			String value = lower(node.asString());
			if ("true".equals(value) || "false".equals(value)) {
				return "true".equals(value);
			}
		}
		return null;
	}

	private static String text(JsonNode root, String... paths) {
		JsonNode node = at(root, List.of(paths));
		return (Objects.isNull(node) || node.isObject() || node.isArray()) ? "" : node.asText();
	}

	private static String lower(String value) {
		return Objects.isNull(value) ? "" : value.toLowerCase(Locale.ROOT);
	}
}
