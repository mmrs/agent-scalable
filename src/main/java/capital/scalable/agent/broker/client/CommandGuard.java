package capital.scalable.agent.broker.client;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Decides whether a broker command may run, before any process exists.
 *
 * <p>Two lists, and the deny list wins: adding a write command to the allow list by accident must
 * not be enough to enable it. A denied entry covers every command extending it word by word, so
 * {@code broker trade} bars {@code broker trade buy} without colliding with {@code broker tradelog}.
 *
 * <p>Commands are matched, never assembled. The caller names a command and supplies typed flags —
 * there is no positional slot an instrument identifier could arrive in carrying a subcommand.
 */
public class CommandGuard {

	/** Refused because the command is denied or simply not allowed. */
	public static class ForbiddenCommandException extends SecurityException {

		ForbiddenCommandException(String message) {
			super(message);
		}
	}

	/**
	 * Refused because only the user may run it. Login and logout are the user's own supervised
	 * actions; the agent never performs them on its own initiative.
	 */
	public static class SupervisedCommandException extends ForbiddenCommandException {

		SupervisedCommandException(String message) {
			super(message);
		}
	}

	private static final Set<String> SUPERVISED = Set.of("login", "logout", "installation-code");

	private final Set<String> denied;

	private final Set<String> allowed;

	/** Whether the one read-only sign-in the user may ask for is enabled. Off unless named. */
	private final boolean readOnlySignIn;

	public CommandGuard(List<String> denied, List<String> allowed) {
		this(denied, allowed, false);
	}

	public CommandGuard(List<String> denied, List<String> allowed, boolean readOnlySignIn) {
		this.denied = Set.copyOf(denied);
		this.allowed = Set.copyOf(allowed);
		this.readOnlySignIn = readOnlySignIn;
	}

	/**
	 * The one exception to supervised authentication: the read-only sign-in the user asks for,
	 * finished by the user with their own credentials and MFA. A separate gate, not an
	 * allow-list entry, so {@link #check} still refuses {@code login} in every other form.
	 *
	 * @throws SupervisedCommandException when the read-only sign-in is not enabled
	 */
	public void checkReadOnlySignIn() {
		if (!this.readOnlySignIn) {
			throw new SupervisedCommandException("The read-only sign-in is yours to run, "
					+ "not the agent's. Run it yourself in a terminal.");
		}
	}

	/** Whether the denied entry covers the command: exactly, or as a leading word sequence. */
	private static boolean covers(String denied, String command) {
		return command.equals(denied) || command.startsWith(denied + " ");
	}

	/**
	 * @throws SupervisedCommandException when only the user may run it
	 * @throws ForbiddenCommandException when it is denied or not allowed
	 */
	public void check(String command) {
		String normalised = Objects.isNull(command) ? "" : command.strip();
		String head = normalised.isEmpty() ? "" : normalised.split("\\s+")[0];

		// Denial first, and independently — an allow-list entry must never override it. Matched by word
		// prefix, not exact string: `broker trade` must bar `broker trade limit` even though that variant
		// was never enumerated.
		if (this.denied.stream().anyMatch(entry -> covers(entry, normalised))) {
			if (SUPERVISED.contains(head)) {
				throw new SupervisedCommandException("`sc " + normalised + "` is yours to run, "
						+ "not the agent's. Authentication is always supervised — the agent never "
						+ "logs in or out on its own. Run it yourself in a terminal, then re-run "
						+ "the agent.");
			}
			throw new ForbiddenCommandException("`sc " + normalised + "` is denied. This agent "
					+ "monitors only; it cannot place, cancel or modify anything.");
		}

		if (!this.allowed.contains(normalised)) {
			throw new ForbiddenCommandException("`sc " + normalised + "` is not allowed. This "
					+ "agent is read-only and cannot run it. Allowed: "
					+ String.join(", ", new TreeSet<>(this.allowed)));
		}
	}

	/** Every command this guard would permit — the agent's entire reachable broker surface. */
	public Set<String> permitted() {
		return this.allowed.stream().filter(command -> {
			try {
				check(command);
				return true;
			}
			catch (ForbiddenCommandException ex) {
				return false;
			}
		}).collect(Collectors.toUnmodifiableSet());
	}
}
