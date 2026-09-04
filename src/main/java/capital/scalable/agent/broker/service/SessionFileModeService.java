package capital.scalable.agent.broker.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * string ever leaves this class: nothing else is returned, retained or logged, and no failure
 * is reported with the file's contents attached.
 *
 * <p>A test pins this as the only production class that reads it. The cost of the probe is that
 * credentials pass through the JVM at all, which is worth paying once, here, and nowhere else.
 */
public class SessionFileModeService {

	private static final ObjectMapper MAPPER = new ObjectMapper();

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
			JsonNode mode = Objects.isNull(root) || !root.isObject() ? null : root.get("mode");
			return Objects.nonNull(mode) && mode.isString()
					? mode.asString().toLowerCase(Locale.ROOT) : "";
		}
		catch (IOException | RuntimeException ex) {
			// Deliberately silent, exception included: anything said about this file risks saying
			// it with a token in hand. An unreadable session file is not an error worth that.
			return "";
		}
	}
}
