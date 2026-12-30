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
 * <p>Never assumes. Two sources in order: what the CLI reports, then — only where it reports
 * nothing — the scope the session file records as declared at sign-in.
 *
 * <p>Where neither answers, the answer is {@link SessionMode#UNKNOWN}. Reporting READ-ONLY there
 * would claim a guarantee nobody checked, and that badge appears on every artifact.
 *
 * <p>The distinction between "the CLI has nothing to say about scope" and "the call failed"
 * matters to the user, because only one of them is worth investigating. An amber badge that can
 * never clear trains the eye to skip amber badges.
 */
public class SessionModeDetectorService {

	private final SessionFileModeService sessionFile;

	/** Sees only what the CLI says — the shape a run with no session file on disk has. */
	public SessionModeDetectorService() {
		this(SessionFileModeService.disabled());
	}

	public SessionModeDetectorService(SessionFileModeService sessionFile) {
		this.sessionFile = sessionFile;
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

	/** Words that name a write; substrings, so "trade" does not cover "trading" and both are listed. */
	private static final List<String> WRITE_SCOPE_HINTS = List.of("trade", "trading", "write", "order",
			"execute", "buy", "sell", "transfer", "withdraw", "payment");

	/**
	 * Read-only, on the strength of what the session declares rather than what the broker grants.
	 *
	 * <p>Worth stating in full wherever the badge is explained: the CLI was told to refuse writes
	 * and does, but the token behind it is unchanged, so this is the client's own constraint.
	 */
	public static final String DECLARED_READ_ONLY =
			"declared read-only at sign-in, recorded in `sc`'s session file and enforced by the "
					+ "CLI binary. Not a broker-side scope — no `sc` command reports one.";

	/** The CLI answered; it simply does not report scope. Distinct from a failed call. */
	/** The detail prefix of a check that failed to reach an answer, which is no answer at all. */
	public static final String COULD_NOT_DETERMINE = "could not determine: ";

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
			Status reported = fromWhoami(client.run("whoami"));
			// The CLI's own answer always wins. The file is consulted only where there is none, so
			// an `sc` that starts reporting scope takes precedence here without a change.
			return reported.session() == SessionMode.UNKNOWN ? fromSessionFile(reported) : reported;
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
			return new Status(SessionMode.UNKNOWN, null, COULD_NOT_DETERMINE + ex.getMessage());
		}
	}

	/**
	 * The scope the session declares on disk, where the CLI's output had none.
	 *
	 * <p>Only the read-only declaration is recognised. A session that can write stays UNKNOWN
	 * rather than being badged READ-WRITE from a string this project has never seen.
	 *
	 * <p>The write side of that vocabulary is unobserved, and guessing it would stamp a wrong
	 * badge on every artifact rather than an honest "not known".
	 */
	private Status fromSessionFile(Status reported) {
		return declaresReadOnly(this.sessionFile.declaredMode())
				? new Status(SessionMode.READ_ONLY, reported.subject(), DECLARED_READ_ONLY)
				: reported;
	}

	/** Whether the check failed rather than answered, so a stored answer should stand. */
	public static boolean indeterminate(Status status) {
		return status.session() == SessionMode.UNKNOWN && Objects.nonNull(status.detail())
				&& status.detail().startsWith(COULD_NOT_DETERMINE);
	}

	/** Whether a mode the session file declares is the read-only one; never true for a write word. */
	public static boolean declaresReadOnly(String declared) {
		return declared.contains("read")
				&& (declared.contains("only") || declared.endsWith("ro"))
				&& WRITE_SCOPE_HINTS.stream().noneMatch(declared::contains);
	}

	Status fromWhoami(JsonNode payload) {
		String subject = subjectOf(payload);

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
			// "read" plus an only-ish token, rather than three fixed spellings: "read only" with a
			// space is a real CLI rendering, and a fixed-spelling match falls through to UNKNOWN
			// on it.
			if (mode.contains("read") && (mode.contains("only") || mode.endsWith("ro"))) {
				return new Status(SessionMode.READ_ONLY, subject, "reported as " + mode);
			}
		}

		JsonNode scopes = at(payload, SCOPE_PATHS);
		if (Objects.nonNull(scopes) && scopes.isArray() && !scopes.isEmpty()) {
			boolean writable = false;
			for (JsonNode scope : scopes) {
				String value = lower(scope.asString());
				writable |= WRITE_SCOPE_HINTS.stream().anyMatch(value::contains);
			}
			return new Status(writable ? SessionMode.READ_WRITE : SessionMode.READ_ONLY,
					subject, "derived from granted scopes");
		}

		return new Status(SessionMode.UNKNOWN, subject, NO_SCOPE_REPORTED);
	}

	/**
	 * Who the session belongs to, flat spellings first.
	 *
	 * <p>1.0.0 nests the person under {@code result.personOverview}, which no flat probe reaches, so
	 * a flat-only lookup leaves the subject blank on every badge. The name is assembled from its
	 * parts, since the CLI reports none ready-made, and falls back to the id.
	 */
	private static String subjectOf(JsonNode payload) {
		String flat = text(payload, "subject", "user", "userId", "sub", "email", "name");
		if (!flat.isBlank()) {
			return flat;
		}
		String first = text(payload, "result.personOverview.personalDetails.firstName");
		String last = text(payload, "result.personOverview.personalDetails.lastName");
		String name = (first + " " + last).strip();
		return name.isBlank() ? text(payload, "result.personOverview.id") : name;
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
		return (Objects.isNull(node) || node.isObject() || node.isArray()) ? "" : node.asString();
	}

	private static String lower(String value) {
		return Objects.isNull(value) ? "" : value.toLowerCase(Locale.ROOT);
	}
}
