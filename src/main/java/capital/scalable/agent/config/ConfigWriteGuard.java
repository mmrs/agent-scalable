package capital.scalable.agent.config;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Decides which settings may be changed through the agent, and which only by hand.
 *
 * <p>Rule 4 exists because a single plausible sentence — "just let it trade for me" — should not
 * be able to dismantle the safety model. Thresholds are the user's to tune conversationally;
 * anything that governs what the agent is *allowed to do* is not.
 *
 * <p>This is the check that has to exist before any configuration-writing tool is exposed. In the
 * Python system the same rule lived in the {@code instruct} skill's prose, which is guidance to a
 * model rather than a property of the system — and guidance no other MCP host would ever read.
 */
public class ConfigWriteGuard {

	/** A write that would have changed what the agent is permitted to do. */
	public static class ProtectedSettingException extends SecurityException {

		ProtectedSettingException(String message) {
			super(message);
		}
	}

	/** Sections and keys no conversational path may touch. */
	private static final List<String> PROTECTED_PREFIXES = List.of(
			"safety",            // the whole section: allow_trading, require_read_only, the lists
			"agent.mode",        // MONITOR vs anything else
			"cli.allowed",       // the reachable broker surface
			"cli.denied");

	private static final List<String> PROTECTED_KEYS = List.of(
			"allow_trading", "allow-trading",
			"require_read_only", "require-read-only",
			"never_auto_login", "never-auto-login",
			"allowed_commands", "allowed-commands",
			"denied_commands", "denied-commands",
			"on_mode_mismatch", "on-mode-mismatch",
			"mode");

	/**
	 * @throws ProtectedSettingException when the path governs what the agent may do
	 */
	public void check(String path) {
		String normalised = Objects.isNull(path) ? "" : path.strip().toLowerCase(Locale.ROOT);

		if (normalised.isEmpty()) {
			throw new ProtectedSettingException("No setting named. Nothing was changed.");
		}

		// The agent.* spellings: everything application.yaml holds and the database may not.
		if (SettingsCatalogue.isProtected(normalised)) {
			throw refusal(path);
		}
		for (String prefix : PROTECTED_PREFIXES) {
			if (normalised.equals(prefix) || normalised.startsWith(prefix + ".")) {
				throw refusal(path);
			}
		}
		// Also matched on the last segment, so `[safety] allow_trading` and a bare
		// `allow_trading` are refused identically however the caller spells the path.
		String leaf = normalised.contains(".")
				? normalised.substring(normalised.lastIndexOf('.') + 1)
				: normalised;
		if (PROTECTED_KEYS.contains(leaf)) {
			throw refusal(path);
		}
	}

	/** Whether a setting may be written, without throwing — for listing what is tunable. */
	public boolean isWritable(String path) {
		try {
			check(path);
			return true;
		}
		catch (ProtectedSettingException ex) {
			return false;
		}
	}

	private static ProtectedSettingException refusal(String path) {
		return new ProtectedSettingException(("'%s' governs what this agent is allowed to do, so "
				+ "it is deliberately outside this path. Edit it by hand in application.yaml if "
				+ "you mean to change it. Nothing was changed.").formatted(path));
	}
}
