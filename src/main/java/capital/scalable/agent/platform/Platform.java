package capital.scalable.agent.platform;

import java.util.Locale;

/**
 * The only place this application knows what operating system it is on.
 *
 * <p>Everything above here — the engine, the MCP surface, scheduling, reports — is portable. Two
 * things are not, and both are collected behind this seam rather than scattered as inline checks:
 * how a process is kept running, and how a desktop notification is raised.
 *
 * <p>Detection is separate from behaviour on purpose, so a descriptor for another platform can be
 * generated from this one — a systemd unit is worth producing on a Mac.
 *
 * <p>The server runs on macOS and Linux only. Windows is deliberately not a constant here: a
 * Windows host lands in {@link #UNKNOWN}, where both seams degrade to no-ops rather than to a
 * supervisor file nobody installs.
 */
public enum Platform {

	MACOS("launchd"),
	LINUX("systemd"),
	/** Something else, Windows included. Everything portable still works; the two seams no-op. */
	UNKNOWN("none");

	private final String supervisor;

	Platform(String supervisor) {
		this.supervisor = supervisor;
	}

	public String supervisor() {
		return this.supervisor;
	}

	/** Whether this platform has a desktop notifier the agent can reach. */

	public static Platform current() {
		return of(System.getProperty("os.name", ""));
	}

	static Platform of(String osName) {
		String name = osName.toLowerCase(Locale.ROOT);
		if (name.contains("mac") || name.contains("darwin")) {
			return MACOS;
		}
		if (name.contains("nux") || name.contains("nix") || name.contains("aix")) {
			return LINUX;
		}
		return UNKNOWN;
	}
}
