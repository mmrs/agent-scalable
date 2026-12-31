package capital.scalable.agent.broker.client;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.broker.exception.BrokerException;

/**
 * Turns one {@code sc} response into data or into the right failure.
 *
 * <p>The envelope decides success, never the exit code. {@code sc whoami} was observed returning
 * <em>exit 0</em> while reporting {@code "Token refresh requires a new login"} — trusting the exit
 * status would read an authentication failure as a successful call and carry on with no data.
 *
 * <p>Classification is by error code first and message text only as a fallback, because codes are
 * stable and prose is not — but the prose fallback exists because the observed failure above
 * arrived without a machine-readable code at all.
 */
public class EnvelopeReader {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final List<String> SESSION_CODES = List.of(
			"no_session", "session_expired", "unauthorized", "unauthenticated",
			"token_expired", "auth_required");

	private static final List<String> SESSION_MARKERS = List.of(
			"no active session", "not logged in", "unauthorized", "unauthenticated",
			"token expired", "session expired", "token refresh", "please log in",
			"re-authenticate", "invalid_grant");

	/**
	 * The status code as its own token only. As a bare substring it matched any error whose text
	 * happened to contain those three digits — a request id, an amount — and a transient failure
	 * misclassified as an expired session is never retried and tells the user to log in.
	 */
	private static final Pattern HTTP_401 = Pattern.compile("(?<![0-9])401(?![0-9])");

	private static final List<String> NOT_ALLOW_LISTED_MARKERS = List.of(
			"allowlist", "allow-listed", "allow listed", "installation code", "not_allowlisted");

	/**
	 * @param stdout what {@code sc} printed
	 * @param exitCode retained for diagnostics only; it does not decide success
	 * @return the {@code data} node on success
	 */
	public JsonNode read(String command, String stdout, int exitCode) {
		JsonNode envelope;
		try {
			envelope = MAPPER.readTree(stdout);
		}
		catch (RuntimeException ex) {
			// Unparseable output is a failure even at exit 0: there is no data to trust.
			throw new BrokerException("`sc " + command + "` returned output that is not a JSON "
					+ "envelope (exit " + exitCode + ").", ex);
		}

		if (Objects.isNull(envelope) || !envelope.isObject()) {
			throw new BrokerException("`sc " + command + "` returned no envelope (exit "
					+ exitCode + ").");
		}

		JsonNode ok = envelope.get("ok");
		if (Objects.nonNull(ok) && ok.isBoolean() && ok.asBoolean()) {
			JsonNode data = envelope.get("data");
			return Objects.isNull(data) ? MAPPER.createObjectNode() : data;
		}

		throw classify(command, envelope, exitCode);
	}

	private static BrokerException classify(String command, JsonNode envelope, int exitCode) {
		JsonNode error = envelope.get("error");
		String code = text(error, "code").toLowerCase(Locale.ROOT);
		String message = text(error, "message");
		String blob = (code + " " + message).toLowerCase(Locale.ROOT);

		// Exit 0 with a structured code: the CLI answered, and the answer is that the record is
		// not there — `broker_transaction_not_found` on an id the broker does not hold.
		//
		// The exact code, not the substring family: a delete rests on this classification, and a
		// future not-found of some OTHER thing — a session, a portfolio — must read as an ordinary
		// failure that keeps the row, never as proof a trade was retracted.
		if (code.equals("broker_transaction_not_found")) {
			throw new BrokerException.NotFound(message);
		}
		if (code.contains("rate_limit") || blob.contains("rate limit")) {
			throw new BrokerException.RateLimited(message.isBlank()
					? "Wait a few minutes and try again." : message);
		}
		if (NOT_ALLOW_LISTED_MARKERS.stream().anyMatch(blob::contains)) {
			throw new BrokerException.NotAllowListed();
		}
		if (SESSION_CODES.contains(code) || SESSION_MARKERS.stream().anyMatch(blob::contains)
				|| HTTP_401.matcher(blob).find()) {
			throw new BrokerException.SessionExpired();
		}
		return new BrokerException("`sc " + command + "` failed (exit " + exitCode + "): "
				+ (message.isBlank() ? envelope.toString() : message));
	}

	private static String text(JsonNode node, String field) {
		if (Objects.isNull(node)) {
			return "";
		}
		JsonNode value = node.get(field);
		return (Objects.isNull(value) || value.isNull()) ? "" : value.asString();
	}
}
