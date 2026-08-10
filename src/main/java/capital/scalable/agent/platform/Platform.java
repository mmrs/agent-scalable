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
 * generated from this one — a Windows service file is worth producing on a Mac.
 */
public enum Platform {

	MACOS("launchd"),
	LINUX("systemd"),
	WINDOWS("windows-service"),
	/** Something else. Everything portable still works; the two seams degrade to no-ops. */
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
		if (name.contains("win")) {
			return WINDOWS;
		}
		// Checked after Windows: "windows" contains no "nux", but ordering this way keeps the
		// intent obvious rather than relying on that.
		if (name.contains("nux") || name.contains("nix") || name.contains("aix")) {
			return LINUX;
		}
		return UNKNOWN;
	}
}
